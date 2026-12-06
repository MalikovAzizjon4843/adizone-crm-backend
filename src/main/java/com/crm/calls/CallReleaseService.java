package com.crm.calls;

import com.crm.entity.CallAppRelease;
import com.crm.entity.CallDevice;
import com.crm.entity.User;
import com.crm.exception.CodedException;
import com.crm.repository.CallAppReleaseRepository;
import com.crm.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Ilova relizlari (V94, docs/design/calls.md §7.5): SUPER_ADMIN APK yuklaydi, ilova {@code GET app/version} orqali
 * eng so'nggisini biladi, istalgan kishi {@code GET /api/calls/download/latest.apk} orqali yuklab oladi.
 *
 * <ul>
 *   <li>"Eng so'nggi" — faol relizlardan eng katta {@code versionCode}. Nofaol qilish — ortga qaytarish.</li>
 *   <li>Yangi {@code versionCode} mavjud relizlarning ENG KATTASIDAN (nofaollari ham) katta bo'lishi shart —
 *       Android kichik versionCode'li APK ni ustidan o'rnatmaydi.</li>
 *   <li>Fayl {@code .part} ga yo'l-yo'lakay SHA-256 bilan yoziladi, keyin atomik ko'chiriladi; ZIP imzosi
 *       ({@code PK\3\4}) bo'lmasa — rad etiladi.</li>
 * </ul>
 */
@Slf4j
@Service
public class CallReleaseService {

    public static final String DOWNLOAD_PATH = "/api/calls/download/latest.apk";
    public static final String APK_MIME = "application/vnd.android.package-archive";

    static final int NOTES_MAX = 2000;
    private static final Pattern VERSION_NAME = Pattern.compile("[0-9A-Za-z][0-9A-Za-z._-]{0,49}");
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    private final CallAppReleaseRepository releaseRepository;
    private final UserRepository userRepository;
    private final CallsProperties properties;
    private final TransactionTemplate tx;
    private final Clock billingClock;
    private final String downloadUrl;
    /** versionCode tekshiruvi + saqlash — parallel ikki yuklash "kattaroq" qoidasini buzmasin (bitta nusxa, §10). */
    private final Object saveLock = new Object();

    public CallReleaseService(CallAppReleaseRepository releaseRepository, UserRepository userRepository,
                              CallsProperties properties, TransactionTemplate tx, Clock billingClock,
                              @Value(value = "${app.base-url:https://api.adizone.uz}") String baseUrl) {
        this.releaseRepository = releaseRepository;
        this.userRepository = userRepository;
        this.properties = properties;
        this.tx = tx;
        this.billingClock = billingClock;
        String base = baseUrl == null ? "" : baseUrl.trim();
        this.downloadUrl = (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + DOWNLOAD_PATH;
    }

    public record Download(Resource resource, String filename, String sha256) {
    }

    // ── SA ───────────────────────────────────────────────────────────────

    public CallDtos.ReleaseItem upload(User actor, MultipartFile apk, Integer versionCode, String versionName,
                                       String notes, Integer minSupportedVersionCode) {
        if (versionCode == null || versionCode < 1) {
            throw CodedException.badRequest("calls.release.versionCode");
        }
        String name = versionName == null ? "" : versionName.trim();
        if (!VERSION_NAME.matcher(name).matches()) {
            throw CodedException.badRequest("calls.release.versionName");
        }
        validateMinSupported(minSupportedVersionCode, versionCode);
        String note = notes == null || notes.isBlank() ? null : notes.trim();
        if (note != null && note.length() > NOTES_MAX) {
            throw CodedException.badRequest("calls.release.notesTooLong", NOTES_MAX);
        }
        if (apk == null || apk.isEmpty()) {
            throw CodedException.badRequest("calls.release.empty");
        }
        long max = properties.getApkMaxBytes();
        if (apk.getSize() > max) {
            throw CodedException.badRequest("calls.release.tooLarge", max / (1024 * 1024));
        }
        // Erta rad etish (faylni yozmasdan); yakuniy tekshiruv — saveLock ichida
        requireGreaterThanExisting(versionCode);

        Path root = root();
        String relative = String.format(Locale.ROOT, "adizone-calls-%d-%s.apk", versionCode,
            UUID.randomUUID().toString().substring(0, 8));
        Path target = root.resolve(relative).normalize();
        Path temp = target.resolveSibling(target.getFileName() + ".part");
        String sha256;
        long size;
        try {
            Files.createDirectories(root);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            size = copyHashing(apk, temp, digest, max);
            sha256 = HexFormat.of().formatHex(digest.digest());
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | NoSuchAlgorithmException e) {
            deleteQuietly(temp);
            log.error("Ilova relizi (versionCode {}) saqlanmadi: {}", versionCode, e.getMessage());
            throw new CodedException(HttpStatus.INTERNAL_SERVER_ERROR, "calls.release.storageError");
        }

        CallAppRelease saved;
        synchronized (saveLock) {
            try {
                saved = tx.execute(s -> {
                    requireGreaterThanExisting(versionCode);
                    return releaseRepository.saveAndFlush(CallAppRelease.builder()
                        .versionCode(versionCode)
                        .versionName(name)
                        .filePath(relative)
                        .sha256(sha256)
                        .sizeBytes(size)
                        .minSupportedVersionCode(minSupportedVersionCode)
                        .notes(note)
                        .active(true)
                        .uploadedBy(actor != null ? actor.getId() : null)
                        .createdAt(LocalDateTime.now(billingClock))
                        .build());
                });
            } catch (CodedException e) {
                deleteQuietly(target);
                throw e;
            } catch (DataIntegrityViolationException e) {
                // UNIQUE (version_code) — boshqa nusxa / qo'lda qo'shilgan qator yutdi
                deleteQuietly(target);
                throw notGreater();
            }
        }
        log.info("Ilova relizi yuklandi: #{} versionCode={} versionName={} minSupported={} size={} sha256={} (user #{})",
            saved.getId(), versionCode, name, minSupportedVersionCode, size, sha256,
            actor != null ? actor.getId() : null);
        return toItem(saved, latest().map(CallAppRelease::getId).orElse(null), actor);
    }

    @Transactional(readOnly = true)
    public List<CallDtos.ReleaseItem> list() {
        List<CallAppRelease> releases = releaseRepository.findAllByOrderByVersionCodeDesc();
        Long latestId = releases.stream().filter(CallAppRelease::isActive).findFirst()
            .map(CallAppRelease::getId).orElse(null);
        Map<Long, User> users = userRepository.findAllById(releases.stream().map(CallAppRelease::getUploadedBy)
                .filter(Objects::nonNull).collect(Collectors.toSet())).stream()
            .collect(Collectors.toMap(User::getId, Function.identity()));
        return releases.stream()
            .map(r -> toItem(r, latestId, r.getUploadedBy() != null ? users.get(r.getUploadedBy()) : null))
            .toList();
    }

    /** Faollashtirish / nofaol qilish va {@code minSupportedVersionCode}. Berilmagan maydon o'zgarmaydi. */
    @Transactional
    public CallDtos.ReleaseItem update(Long id, CallDtos.ReleasePatchRequest request, User actor) {
        CallAppRelease release = releaseRepository.findById(id)
            .orElseThrow(() -> CodedException.notFound("calls.release.notFound"));
        if (request != null) {
            if (request.minSupportedVersionCode() != null) {
                validateMinSupported(request.minSupportedVersionCode(), release.getVersionCode());
                release.setMinSupportedVersionCode(request.minSupportedVersionCode());
            }
            if (request.active() != null) {
                release.setActive(request.active());
            }
        }
        releaseRepository.saveAndFlush(release);
        log.info("Ilova relizi #{} (versionCode {}) o'zgartirildi: active={}, minSupported={} (user #{})",
            id, release.getVersionCode(), release.isActive(), release.getMinSupportedVersionCode(),
            actor != null ? actor.getId() : null);
        return toItem(release, latest().map(CallAppRelease::getId).orElse(null),
            release.getUploadedBy() != null ? userRepository.findById(release.getUploadedBy()).orElse(null) : null);
    }

    // ── Ilova va ochiq yuklab olish ──────────────────────────────────────

    /** Faol relizlardan eng katta versionCode. */
    public Optional<CallAppRelease> latest() {
        return releaseRepository.findFirstByActiveTrueOrderByVersionCodeDesc();
    }

    /** Eng so'nggi versiya nomi: faol reliz, yo'q bo'lsa {@code app.calls.app.latest-version}. */
    public String latestVersionName() {
        return latest().map(CallAppRelease::getVersionName).orElseGet(() -> properties.getApp().getLatestVersion());
    }

    /** Qurilma ilovasi eng so'nggi versiyadan past ({@code appVersion} noma'lum — {@code false}). */
    static boolean isOutdated(String appVersion, String latestVersionName) {
        return appVersion != null && !appVersion.isBlank() && latestVersionName != null
            && AppVersions.compare(appVersion, latestVersionName) < 0;
    }

    /**
     * {@code GET app/version} javobi. {@code device} — yaroqli token bilan kelgan qurilma ({@code null} — tokensiz,
     * yaroqsiz yoki bekor qilingan token: oddiy javob); {@code appVersionHeader} — {@code X-App-Version}.
     */
    public CallDtos.VersionResponse versionInfo(CallDevice device, String appVersionHeader) {
        CallsProperties.App app = properties.getApp();
        Optional<CallAppRelease> latest = latest();
        String latestName = latest.map(CallAppRelease::getVersionName).orElseGet(app::getLatestVersion);
        CallDtos.VersionDevice deviceInfo = null;
        if (device != null) {
            String appVersion = appVersionHeader != null && !appVersionHeader.isBlank()
                ? appVersionHeader.trim() : device.getAppVersion();
            deviceInfo = new CallDtos.VersionDevice(device.getId(), appVersion, isOutdated(appVersion, latestName),
                isOutdated(appVersion, app.getMinSupportedVersion()));
        }
        CallDtos.VersionDevice d = deviceInfo;
        return latest
            .map(r -> new CallDtos.VersionResponse(r.getVersionName(), app.getMinSupportedVersion(), downloadUrl,
                downloadUrl, r.getVersionCode(), r.getVersionName(), r.getMinSupportedVersionCode(), r.getSha256(),
                r.getSizeBytes(), r.getNotes(), r.getCreatedAt(), d))
            .orElseGet(() -> new CallDtos.VersionResponse(app.getLatestVersion(), app.getMinSupportedVersion(),
                app.getApkUrl(), null, null, null, null, null, null, null, null, d));
    }

    /** Ochiq yuklab olish — eng so'nggi faol reliz. Reliz yo'q yoki fayl diskda yo'q — 404. */
    public Download download() {
        CallAppRelease r = latest().orElseThrow(() -> CodedException.notFound("calls.release.none"));
        Path root = root();
        Path file = root.resolve(r.getFilePath()).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            log.warn("Ilova relizi #{} (versionCode {}) fayli diskda yo'q: {}", r.getId(), r.getVersionCode(),
                r.getFilePath());
            throw CodedException.notFound("calls.release.none");
        }
        return new Download(new FileSystemResource(file), "adizone-calls-" + r.getVersionName() + ".apk",
            r.getSha256());
    }

    // ── Yordamchilar ─────────────────────────────────────────────────────

    private void requireGreaterThanExisting(int versionCode) {
        Integer currentMax = releaseRepository.findFirstByOrderByVersionCodeDesc()
            .map(CallAppRelease::getVersionCode).orElse(null);
        if (currentMax != null && versionCode <= currentMax) {
            throw new CodedException(HttpStatus.CONFLICT, "calls.release.versionCodeNotGreater", currentMax);
        }
    }

    private CodedException notGreater() {
        Integer currentMax = releaseRepository.findFirstByOrderByVersionCodeDesc()
            .map(CallAppRelease::getVersionCode).orElse(0);
        return new CodedException(HttpStatus.CONFLICT, "calls.release.versionCodeNotGreater", currentMax);
    }

    private static void validateMinSupported(Integer minSupported, int versionCode) {
        if (minSupported != null && (minSupported < 1 || minSupported > versionCode)) {
            throw CodedException.badRequest("calls.release.minSupported", versionCode);
        }
    }

    private CallDtos.ReleaseItem toItem(CallAppRelease r, Long latestId, User uploader) {
        boolean latest = r.getId().equals(latestId);
        return new CallDtos.ReleaseItem(r.getId(), r.getVersionCode(), r.getVersionName(), r.getSha256(),
            r.getSizeBytes(), r.getMinSupportedVersionCode(), r.getNotes(), r.isActive(), latest,
            CallDtos.UserRef.of(uploader), r.getCreatedAt(), latest ? downloadUrl : null);
    }

    private Path root() {
        return Paths.get(properties.getApkDir()).toAbsolutePath().normalize();
    }

    /** Nusxalaydi va hash'laydi; chegaradan oshsa yoki ZIP imzosi bo'lmasa — {@code .part} o'chiriladi, 400. */
    private static long copyHashing(MultipartFile file, Path temp, MessageDigest digest, long max) throws IOException {
        long total = 0;
        byte[] head = new byte[ZIP_MAGIC.length];
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = file.getInputStream(); OutputStream out = Files.newOutputStream(temp)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                for (int i = 0; i < n && total + i < head.length; i++) {
                    head[(int) total + i] = buf[i];
                }
                total += n;
                if (total > max) {
                    throw CodedException.badRequest("calls.release.tooLarge", max / (1024 * 1024));
                }
                digest.update(buf, 0, n);
                out.write(buf, 0, n);
            }
            if (total < head.length || !Arrays.equals(head, ZIP_MAGIC)) {
                throw CodedException.badRequest("calls.release.notApk");
            }
        } catch (CodedException e) {
            deleteQuietly(temp);
            throw e;
        }
        return total;
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            log.warn("Fayl o'chirilmadi: {} ({})", p, e.getMessage());
        }
    }
}
