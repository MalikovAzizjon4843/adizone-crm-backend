package com.crm.calls;

import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ilova relizlari (V94, docs/design/calls.md §7.5): SA yuklash / ro'yxat / PATCH, ochiq {@code GET app/version}
 * (token ixtiyoriy), ochiq {@code GET /api/calls/download/latest.apk}, qurilmalar ro'yxatidagi {@code outdated}.
 */
class CallReleaseTest extends CallsItBase {

    private static final String DOWNLOAD = "/api/calls/download/latest.apk";

    @BeforeEach
    void clearReleasesBefore() {
        jdbc.update("DELETE FROM call_app_releases");
    }

    /** Boshqa test sinflari "eng so'nggi versiya"ni {@code app.calls.app.*} dan kutadi. */
    @AfterEach
    void clearReleasesAfter() {
        jdbc.update("DELETE FROM call_app_releases");
    }

    // ── SA: yuklash, ro'yxat, PATCH ──────────────────────────────────────

    @Test
    void upload_list_patch_versionCodeMustGrow() throws Exception {
        User sa = staff(UserRole.SUPER_ADMIN);
        byte[] apk3 = apk("v3");

        String body = upload(sa, apk3, "3", "1.0.3", "Birinchi reliz", "2")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.versionCode").value(3))
            .andExpect(jsonPath("$.data.versionName").value("1.0.3"))
            .andExpect(jsonPath("$.data.sha256").value(sha256(apk3)))
            .andExpect(jsonPath("$.data.sizeBytes").value(apk3.length))
            .andExpect(jsonPath("$.data.minSupportedVersionCode").value(2))
            .andExpect(jsonPath("$.data.notes").value("Birinchi reliz"))
            .andExpect(jsonPath("$.data.active").value(true))
            .andExpect(jsonPath("$.data.latest").value(true))
            .andExpect(jsonPath("$.data.uploadedBy.id").value(sa.getId().intValue()))
            .andExpect(jsonPath("$.data.downloadUrl", endsWith(DOWNLOAD)))
            .andReturn().getResponse().getContentAsString();
        long id3 = ((Number) JsonPath.read(body, "$.data.id")).longValue();
        String path = jdbc.queryForObject("SELECT file_path FROM call_app_releases WHERE id = ?", String.class, id3);
        assertThat(Files.readAllBytes(apkDir().resolve(path))).isEqualTo(apk3);

        // versionCode — mavjudlarining eng kattasidan katta bo'lishi shart
        upload(sa, apk("dup"), "3", "1.0.3", null, null)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("calls.release.versionCodeNotGreater"));
        upload(sa, apk("old"), "2", "1.0.2", null, null)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("calls.release.versionCodeNotGreater"));

        byte[] apk4 = apk("v4");
        String body4 = upload(sa, apk4, "4", "1.0.4", null, null)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.latest").value(true))
            .andReturn().getResponse().getContentAsString();
        long id4 = ((Number) JsonPath.read(body4, "$.data.id")).longValue();

        mvc.perform(get("/api/calls/releases").with(as(sa)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[0].versionCode").value(4))
            .andExpect(jsonPath("$.data[0].latest").value(true))
            .andExpect(jsonPath("$.data[1].versionCode").value(3))
            .andExpect(jsonPath("$.data[1].latest").value(false))
            .andExpect(jsonPath("$.data[1].downloadUrl").doesNotExist());

        // Nofaol qilish — ortga qaytarish: eng so'nggisi yana 3
        patchRelease(sa, id4, "{\"active\":false}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.active").value(false))
            .andExpect(jsonPath("$.data.latest").value(false));
        mvc.perform(get("/api/calls/releases").with(as(sa)))
            .andExpect(jsonPath("$.data[1].latest").value(true));
        // Nofaol 4 bor — 4 ni qayta yuklab bo'lmaydi (Android kichik versionCode'ni ustidan o'rnatmaydi)
        upload(sa, apk("again"), "4", "1.0.4", null, null).andExpect(status().isConflict());

        // minSupportedVersionCode: 1..versionCode; berilmagan maydon o'zgarmaydi
        patchRelease(sa, id3, "{\"minSupportedVersionCode\":3}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.minSupportedVersionCode").value(3))
            .andExpect(jsonPath("$.data.active").value(true));
        patchRelease(sa, id3, "{\"minSupportedVersionCode\":4}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.minSupported"));
        patchRelease(sa, id3, "{\"minSupportedVersionCode\":0}").andExpect(status().isBadRequest());
        patchRelease(sa, 999_999L, "{\"active\":true}")
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("calls.release.notFound"));
        patchRelease(sa, id4, "{\"active\":true}").andExpect(jsonPath("$.data.latest").value(true));
    }

    @Test
    void upload_validation_andOnlySuperAdmin() throws Exception {
        User sa = staff(UserRole.SUPER_ADMIN);
        User admin = staff(UserRole.ADMIN);

        upload(admin, apk("x"), "1", "1.0.0", null, null).andExpect(status().isForbidden());
        mvc.perform(get("/api/calls/releases").with(as(admin))).andExpect(status().isForbidden());
        patchRelease(admin, 1L, "{\"active\":false}").andExpect(status().isForbidden());
        mvc.perform(get("/api/calls/releases")).andExpect(status().isUnauthorized());

        // ZIP imzosi yo'q — APK emas; .part qolmaydi, qator yozilmaydi
        upload(sa, "not an apk at all".getBytes(), "1", "1.0.0", null, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.notApk"));
        upload(sa, null, "1", "1.0.0", null, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.empty"));
        upload(sa, apk("x"), null, "1.0.0", null, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.versionCode"));
        upload(sa, apk("x"), "0", "1.0.0", null, null)
            .andExpect(jsonPath("$.code").value("calls.release.versionCode"));
        upload(sa, apk("x"), "1", "../../etc", null, null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.versionName"));
        upload(sa, apk("x"), "5", "1.0.5", null, "6")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.minSupported"));
        upload(sa, apk("x"), "5", "1.0.5", "a".repeat(CallReleaseService.NOTES_MAX + 1), null)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("calls.release.notesTooLong"));
        long before = callsProperties.getApkMaxBytes();
        callsProperties.setApkMaxBytes(10);
        try {
            upload(sa, apk("bigger than ten bytes"), "5", "1.0.5", null, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("calls.release.tooLarge"));
        } finally {
            callsProperties.setApkMaxBytes(before);
        }

        assertThat(count("call_app_releases")).isZero();
        if (Files.isDirectory(apkDir())) {
            try (Stream<Path> files = Files.list(apkDir())) {
                assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.endsWith(".part"));
            }
        }
    }

    // ── Ilova: GET app/version ───────────────────────────────────────────

    @Test
    void appVersion_isPublic_tokenOnlyAddsDeviceBlock() throws Exception {
        User sa = staff(UserRole.SUPER_ADMIN);
        String regBody = registerRaw(staff(UserRole.SALES_MANAGER), "ver-" + System.nanoTime())
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long deviceId = ((Number) JsonPath.read(regBody, "$.data.deviceId")).longValue();
        String token = JsonPath.read(regBody, "$.data.deviceToken");

        // Tokensiz — 200, {success, data}; reliz yo'q — app.calls.app.* (eski xatti-harakat)
        mvc.perform(get("/api/calls/app/version"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.latest").value(callsProperties.getApp().getLatestVersion()))
            .andExpect(jsonPath("$.data.minSupported").value(callsProperties.getApp().getMinSupportedVersion()))
            .andExpect(jsonPath("$.data.versionCode").doesNotExist())
            .andExpect(jsonPath("$.data.downloadUrl").doesNotExist())
            .andExpect(jsonPath("$.data.device").doesNotExist());
        // Noto'g'ri token — 401 EMAS, oddiy javob
        mvc.perform(device(get("/api/calls/app/version"), "cd_not-a-real-token"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.device").doesNotExist());
        mvc.perform(device(get("/api/calls/app/version"), "garbage"))
            .andExpect(status().isOk());
        // Qolgan /api/calls/app/** — tokensiz 401
        mvc.perform(get("/api/calls/app/exclusions"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("calls.device.unauthorized"));
        mvc.perform(post("/api/calls/app/heartbeat").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/calls/app/settings")).andExpect(status().isUnauthorized());

        byte[] apk = apk("v7");
        upload(sa, apk, "7", "1.2.0", "Yangi oyna", "5").andExpect(status().isCreated());
        mvc.perform(get("/api/calls/app/version"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.latest").value("1.2.0"))
            .andExpect(jsonPath("$.data.versionName").value("1.2.0"))
            .andExpect(jsonPath("$.data.versionCode").value(7))
            .andExpect(jsonPath("$.data.minSupportedVersionCode").value(5))
            .andExpect(jsonPath("$.data.sha256").value(sha256(apk)))
            .andExpect(jsonPath("$.data.sizeBytes").value(apk.length))
            .andExpect(jsonPath("$.data.notes").value("Yangi oyna"))
            .andExpect(jsonPath("$.data.releasedAt").exists())
            .andExpect(jsonPath("$.data.downloadUrl", startsWith("https://")))
            .andExpect(jsonPath("$.data.downloadUrl", endsWith(DOWNLOAD)))
            .andExpect(jsonPath("$.data.apkUrl", startsWith("https://")))
            .andExpect(jsonPath("$.data.device").doesNotExist());

        // Yaroqli token — qo'shimcha "device"
        mvc.perform(device(get("/api/calls/app/version"), token).header(CallDeviceFilter.VERSION_HEADER, "1.0.0"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.versionCode").value(7))
            .andExpect(jsonPath("$.data.device.deviceId").value((int) deviceId))
            .andExpect(jsonPath("$.data.device.appVersion").value("1.0.0"))
            .andExpect(jsonPath("$.data.device.updateAvailable").value(true))
            .andExpect(jsonPath("$.data.device.upgradeRequired").value(false));

        // Eskirgan ilova: boshqa yo'llarda 426, /version — 200 va upgradeRequired
        String min = callsProperties.getApp().getMinSupportedVersion();
        callsProperties.getApp().setMinSupportedVersion("1.2.0");
        try {
            mvc.perform(device(get("/api/calls/app/exclusions"), token).header(CallDeviceFilter.VERSION_HEADER, "1.0.0"))
                .andExpect(status().is(426));
            mvc.perform(device(get("/api/calls/app/version"), token).header(CallDeviceFilter.VERSION_HEADER, "1.0.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.device.upgradeRequired").value(true));
            mvc.perform(get("/api/calls/app/version").header(CallDeviceFilter.VERSION_HEADER, "1.0.0"))
                .andExpect(status().isOk());
        } finally {
            callsProperties.getApp().setMinSupportedVersion(min);
        }

        // Bekor qilingan token — 401 EMAS, oddiy javob (device yo'q)
        mvc.perform(delete("/api/calls/devices/" + deviceId).with(as(sa)))
            .andExpect(status().isOk());
        mvc.perform(device(get("/api/calls/app/version"), token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.versionCode").value(7))
            .andExpect(jsonPath("$.data.device").doesNotExist());
        mvc.perform(device(get("/api/calls/app/exclusions"), token))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("calls.device.revoked"));
    }

    // ── CORS: ochiq zanjir (admin panel brauzerdan /version ni so'raydi) ──

    @Test
    void publicChain_cors_sameSourceAsAdminChain() throws Exception {
        String admin = "https://admin.adizone.uz";
        String evil = "https://evil.example.com";

        // Preflight — 200 va Access-Control-Allow-Origin
        mvc.perform(options("/api/calls/app/version")
                .header(HttpHeaders.ORIGIN, admin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, admin))
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
        // Haqiqiy so'rov — sarlavha bor, javob odatdagidek
        mvc.perform(get("/api/calls/app/version").header(HttpHeaders.ORIGIN, admin))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, admin))
            .andExpect(jsonPath("$.success").value(true));
        // Tokensiz (mobil ilova — Origin yo'q) — o'zgarmagan
        mvc.perform(get("/api/calls/app/version"))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        // Download yo'li ham shu zanjirda
        mvc.perform(options(DOWNLOAD)
                .header(HttpHeaders.ORIGIN, admin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, admin));

        // Ruxsat etilmagan origin — sarlavha yo'q (CorsFilter rad etadi)
        mvc.perform(options("/api/calls/app/version")
                .header(HttpHeaders.ORIGIN, evil)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        mvc.perform(get("/api/calls/app/version").header(HttpHeaders.ORIGIN, evil))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));

        // Qurilma zanjiri (/api/calls/app/** ning qolgani) — o'zgarmagan: CORS yo'q
        mvc.perform(options("/api/calls/app/exclusions")
                .header(HttpHeaders.ORIGIN, admin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    // ── Ochiq yuklab olish ───────────────────────────────────────────────

    @Test
    void publicDownload_latestActiveApk_withoutAuth() throws Exception {
        User sa = staff(UserRole.SUPER_ADMIN);

        mvc.perform(get(DOWNLOAD))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("calls.release.none"));

        byte[] v1 = apk("first");
        byte[] v2 = apk("second");
        upload(sa, v1, "10", "2.0.0", null, null).andExpect(status().isCreated());
        String body = upload(sa, v2, "11", "2.0.1", null, null).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        long id2 = ((Number) JsonPath.read(body, "$.data.id")).longValue();

        mvc.perform(get(DOWNLOAD))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/vnd.android.package-archive"))
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                containsString("filename=\"adizone-calls-2.0.1.apk\"")))
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + sha256(v2) + "\""))
            .andExpect(content().bytes(v2));

        // Nofaol — oldingisi beriladi
        patchRelease(sa, id2, "{\"active\":false}").andExpect(status().isOk());
        mvc.perform(get(DOWNLOAD))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                containsString("filename=\"adizone-calls-2.0.0.apk\"")))
            .andExpect(content().bytes(v1));

        // Fayl diskdan yo'qolgan — 404 (500 emas)
        String path = jdbc.queryForObject("SELECT file_path FROM call_app_releases WHERE version_code = 10", String.class);
        Files.delete(apkDir().resolve(path));
        mvc.perform(get(DOWNLOAD)).andExpect(status().isNotFound());

        // Ochiq — faqat shu yo'l: /api/calls/** ning qolgani JWT talab qiladi
        mvc.perform(get("/api/calls/download/other.apk")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/calls/devices")).andExpect(status().isUnauthorized());
    }

    // ── Qurilmalar ro'yxati: outdated ────────────────────────────────────

    @Test
    void deviceList_outdatedFlag_andHeartbeatUpdateAvailable() throws Exception {
        User sa = staff(UserRole.SUPER_ADMIN);
        String oldBody = registerRaw(staff(UserRole.SALES_MANAGER), "old-" + System.nanoTime())
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long oldId = ((Number) JsonPath.read(oldBody, "$.data.deviceId")).longValue();
        String oldToken = JsonPath.read(oldBody, "$.data.deviceToken");
        String newBody = registerRaw(staff(UserRole.SALES_MANAGER), "new-" + System.nanoTime())
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long newId = ((Number) JsonPath.read(newBody, "$.data.deviceId")).longValue();
        String newToken = JsonPath.read(newBody, "$.data.deviceToken");

        // Reliz yo'q — app.calls.app.latest-version (1.0.0): 1.0.0 eskirgan emas
        assertOutdated(sa, oldId, false);

        upload(sa, apk("r"), "3", "1.0.3", null, null).andExpect(status().isCreated());
        heartbeat(newToken, "1.0.3").andExpect(jsonPath("$.data.updateAvailable").value(false))
            .andExpect(jsonPath("$.data.settings.latestVersion").value("1.0.3"));
        heartbeat(oldToken, "1.0.0").andExpect(jsonPath("$.data.updateAvailable").value(true));
        assertOutdated(sa, oldId, true);
        assertOutdated(sa, newId, false);

        // Versiyalar raqam bo'laklari bo'yicha: 1.0.10 > 1.0.3
        heartbeat(oldToken, "1.0.10");
        assertOutdated(sa, oldId, false);
    }

    // ── Yordamchilar ─────────────────────────────────────────────────────

    private ResultActions upload(User u, byte[] apk, String versionCode, String versionName, String notes,
                                 String minSupported) throws Exception {
        MockMultipartHttpServletRequestBuilder b = multipart("/api/calls/releases");
        if (apk != null) {
            b.file(new MockMultipartFile("apk", "app-release.apk", CallReleaseService.APK_MIME, apk));
        }
        if (versionCode != null) {
            b.param("versionCode", versionCode);
        }
        if (versionName != null) {
            b.param("versionName", versionName);
        }
        if (notes != null) {
            b.param("notes", notes);
        }
        if (minSupported != null) {
            b.param("minSupportedVersionCode", minSupported);
        }
        return mvc.perform(b.with(as(u)));
    }

    private ResultActions patchRelease(User u, Long id, String json) throws Exception {
        return mvc.perform(patch("/api/calls/releases/" + id).with(as(u))
            .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions heartbeat(String token, String appVersion) throws Exception {
        return mvc.perform(device(post("/api/calls/app/heartbeat"), token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"appVersion\":\"" + appVersion + "\"}"))
            .andExpect(status().isOk());
    }

    private void assertOutdated(User sa, long deviceId, boolean expected) throws Exception {
        String body = mvc.perform(get("/api/calls/devices").with(as(sa)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Boolean> flags = JsonPath.read(body, "$.data[?(@.id == " + deviceId + ")].outdated");
        assertThat(flags).containsExactly(expected);
    }

    /** ZIP imzosi ({@code PK\3\4}) bilan boshlanadigan "APK". */
    private static byte[] apk(String payload) {
        byte[] p = payload.getBytes();
        byte[] out = new byte[4 + p.length];
        out[0] = 0x50;
        out[1] = 0x4B;
        out[2] = 0x03;
        out[3] = 0x04;
        System.arraycopy(p, 0, out, 4, p.length);
        return out;
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private Path apkDir() {
        return Paths.get(callsProperties.getApkDir()).toAbsolutePath().normalize();
    }
}
