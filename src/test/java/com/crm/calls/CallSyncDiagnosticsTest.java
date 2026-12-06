package com.crm.calls;

import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.service.LeadStageService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Prod hodisasi (qurilma KNOWN_ONLY, hamma sync 200, {@code calls} bo'sh): bir raqamda bir nechta lid, formatlangan
 * eski telefonlar ({@code +998 90 045 55 17}), {@code syncFrom} chegarasi (Asia/Tashkent) va javob hisoblagichlari.
 * Soat — 2026-09-15 12:00 Toshkent (07:00Z).
 */
class CallSyncDiagnosticsTest extends CallsItBase {

    @Autowired private LeadStageService leadStageService;

    private String registerWith(User u, String extraJson) throws Exception {
        String body = registerRaw(u, "uid-" + u.getId() + "-" + System.nanoTime(), extraJson)
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.deviceToken");
    }

    private String knownOnly(User u) throws Exception {
        return registerWith(u, ",\"syncMode\":\"KNOWN_ONLY\",\"syncFrom\":\""
            + clock.instant().minusSeconds(86_400) + "\"");
    }

    /** Lid: berilgan holat va yaratilgan vaqt (tartib aniq bo'lsin). */
    private Long lead(String name, String phone, User owner, String status, LocalDateTime createdAt) {
        Long id = lead(name, phone, owner);
        jdbc.update("UPDATE leads SET status = ?, created_at = ? WHERE id = ?", status, createdAt, id);
        return id;
    }

    private static Map<String, Object> at(String key, String direction, String phone, String startedAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("direction", direction);
        m.put("phone", phone);
        m.put("startedAt", startedAt);
        m.put("durationSec", 30);
        return m;
    }

    /** {@code +99877XXXXXXX} → {@code +998 77 XXX XX XX} (CRM'da 17.09.2026 dan oldin shunday saqlangan). */
    private static String spaced(String canonical) {
        String d = canonical.substring(4);
        return "+998 " + d.substring(0, 2) + " " + d.substring(2, 5) + " " + d.substring(5, 7) + " " + d.substring(7);
    }

    private static long num(String body, String path) {
        return ((Number) JsonPath.read(body, path)).longValue();
    }

    // ── Bir raqamda bir nechta lid ───────────────────────────────────────

    @Test
    void knownOnly_twoLeadsOneNumber_savedToNewestOpenLead_thenNewestClosed() throws Exception {
        User sm = staff(UserRole.SALES_MANAGER);
        String token = knownOnly(sm);
        String p = phone();
        String rejected = leadStageService.rejectedCode();
        LocalDateTime base = LocalDateTime.now(clock).minusDays(10);
        lead("Eski ochiq", p, sm, "NEW", base);
        Long newestOpen = lead("Yangi", p, sm, "NEW", base.plusDays(1));
        Long newestClosed = lead("Rad etildi", p, sm, rejected, base.plusDays(2));

        String r = syncOk(token, item("two-1", "OUT", p, 10, 40));
        assertThat((String) JsonPath.read(r, "$.data.results[0].status")).isEqualTo("CREATED");
        assertThat(num(r, "$.data.results[0].contact.leadId")).isEqualTo(newestOpen);
        assertThat(num(r, "$.data.saved")).isEqualTo(1);
        assertThat(num(r, "$.data.skippedUnknown")).isZero();
        assertThat(callRepository.findById(callId(r, 0)).orElseThrow().getLeadId()).isEqualTo(newestOpen);

        // Ochiq lid qolmasa — eng so'nggisi (yopiq bo'lsa ham), xato emas
        jdbc.update("UPDATE leads SET status = ? WHERE phone = ?", rejected, p);
        String r2 = syncOk(token, item("two-2", "IN", p, 5, 20));
        assertThat((String) JsonPath.read(r2, "$.data.results[0].status")).isEqualTo("CREATED");
        assertThat(num(r2, "$.data.results[0].contact.leadId")).isEqualTo(newestClosed);
        assertThat(count("calls")).isEqualTo(2);
    }

    @Test
    void knownOnly_formattedPhonesInCrm_areMatched_butNotLookalikes() throws Exception {
        User sm = staff(UserRole.SALES_MANAGER);
        String token = knownOnly(sm);
        LocalDateTime base = LocalDateTime.now(clock).minusDays(5);

        // Prod holati: bir raqamga 2 lid ("Yangi" va "Rad etildi"), ikkalasi formatlangan holda saqlangan
        String p = phone();
        Long open = lead("Yangi", spaced(p), sm, "NEW", base);
        lead("Rad etildi", "8 (" + p.substring(4, 6) + ") " + p.substring(6, 9) + "-" + p.substring(9),
            sm, leadStageService.rejectedCode(), base.plusDays(1));
        // O'quvchi ham formatlangan
        String sp = phone();
        Long studentId = student("Formatli", spaced(sp).substring(5));
        // Raqamlar ketma-ketligi mos, lekin boshqa (xorijiy) raqam — mos kelmasligi kerak
        String q = phone();
        lead("Xorijiy", "+44 " + q.substring(4), sm, "NEW", base);

        String r = syncOk(token,
            item("fmt-1", "IN", p, 10, 30),
            item("fmt-2", "OUT", sp, 9, 30),
            item("fmt-3", "OUT", q, 8, 30));
        assertThat((String) JsonPath.read(r, "$.data.results[0].status")).isEqualTo("CREATED");
        assertThat(num(r, "$.data.results[0].contact.leadId")).isEqualTo(open);
        assertThat((String) JsonPath.read(r, "$.data.results[1].contact.type")).isEqualTo("STUDENT");
        assertThat(num(r, "$.data.results[1].contact.studentId")).isEqualTo(studentId);
        assertThat((String) JsonPath.read(r, "$.data.results[2].reason")).isEqualTo("UNKNOWN_CONTACT");
        assertThat(num(r, "$.data.saved")).isEqualTo(2);
        assertThat(num(r, "$.data.skippedUnknown")).isEqualTo(1);
    }

    // ── syncFrom chegarasi (Asia/Tashkent) ───────────────────────────────

    @Test
    void syncFrom_boundary_isTashkentLocal_andStartedAtComparedAsInstant() throws Exception {
        User sm = staff(UserRole.SALES_MANAGER);
        // 10:00 Toshkent = 05:00Z
        String token = registerWith(sm, ",\"syncMode\":\"KNOWN_ONLY\",\"syncFrom\":\"2026-09-15T10:00:00+05:00\"");
        assertThat(jdbc.queryForObject("SELECT sync_from FROM call_devices WHERE user_id = ? AND revoked_at IS NULL",
            LocalDateTime.class, sm.getId())).isEqualTo(LocalDateTime.of(2026, 9, 15, 10, 0, 0));
        String p = phone();
        lead("Chegara", p, sm);

        String r = syncOk(token,
            at("b-1", "OUT", p, "2026-09-15T04:59:59Z"),          // 09:59:59 Toshkent — oldin
            at("b-2", "OUT", p, "2026-09-15T05:00:00Z"),          // 10:00:00 — aynan chegara, olinadi
            at("b-3", "OUT", p, "2026-09-15T10:00:01+05:00"),     // zona bilan, Toshkent
            at("b-4", "OUT", p, "2026-09-15T09:59:59+05:00"));    // 09:59:59 Toshkent — oldin
        assertThat((String) JsonPath.read(r, "$.data.results[0].reason")).isEqualTo("BEFORE_SYNC_FROM");
        assertThat((String) JsonPath.read(r, "$.data.results[1].status")).isEqualTo("CREATED");
        assertThat((String) JsonPath.read(r, "$.data.results[2].status")).isEqualTo("CREATED");
        assertThat((String) JsonPath.read(r, "$.data.results[3].reason")).isEqualTo("BEFORE_SYNC_FROM");
        assertThat(num(r, "$.data.skippedBeforeSyncFrom")).isEqualTo(2);
        assertThat(num(r, "$.data.saved")).isEqualTo(2);
        assertThat(callRepository.findById(callId(r, 1)).orElseThrow().getStartedAt())
            .isEqualTo(LocalDateTime.of(2026, 9, 15, 10, 0, 0));
        assertThat(callRepository.findById(callId(r, 2)).orElseThrow().getStartedAt())
            .isEqualTo(LocalDateTime.of(2026, 9, 15, 10, 0, 1));
    }

    // ── Javob hisoblagichlari va log ─────────────────────────────────────

    @Test
    @ExtendWith(value = OutputCaptureExtension.class)
    void syncResponse_counters_errors_andMaskedInfoLog(CapturedOutput output) throws Exception {
        User sm = staff(UserRole.SALES_MANAGER);
        // syncFrom = 11:00 Toshkent (hozir 12:00)
        String token = registerWith(sm, ",\"syncMode\":\"KNOWN_ONLY\",\"syncFrom\":\""
            + clock.instant().minusSeconds(3600) + "\"");
        String known = phone();
        lead("Ma'lum", known, sm);
        String personal = phone();
        mvc.perform(device(put("/api/calls/app/exclusions"), token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"phone\":\"" + personal + "\"}]}"))
            .andExpect(status().isOk());
        String colleague = phone();
        staff(UserRole.TEACHER, colleague);
        String unknown = phone();

        String r = syncOk(token,
            item("c-saved", "OUT", known, 10, 30),
            item("c-saved", "OUT", known, 10, 30),                  // partiya ichida takror
            item("c-before", "OUT", known, 120, 30),                // 10:00 < 11:00
            item("c-unknown", "IN", unknown, 9, 30),
            item("c-excluded", "IN", personal, 8, 30),
            item("c-staff", "OUT", colleague, 7, 30),
            item("c-hidden", "IN", "", 6, 0),
            item("c-dir", "SIDEWAYS", known, 5, 30),
            item("c-future", "OUT", known, -60, 30));               // 1 soat kelajakda

        // Eski maydonlar
        assertThat(num(r, "$.data.created")).isEqualTo(1);
        assertThat(num(r, "$.data.duplicates")).isEqualTo(1);
        assertThat(num(r, "$.data.skipped")).isEqualTo(5);
        assertThat(num(r, "$.data.rejected")).isEqualTo(2);
        assertThat((List<?>) JsonPath.read(r, "$.data.results")).hasSize(9);
        // Yangi hisoblagichlar
        assertThat(num(r, "$.data.received")).isEqualTo(9);
        assertThat(num(r, "$.data.saved")).isEqualTo(1);
        assertThat(num(r, "$.data.duplicate")).isEqualTo(1);
        assertThat(num(r, "$.data.skippedBeforeSyncFrom")).isEqualTo(1);
        assertThat(num(r, "$.data.skippedUnknown")).isEqualTo(1);
        assertThat(num(r, "$.data.skippedExcluded")).isEqualTo(1);
        assertThat(num(r, "$.data.skippedOther")).isEqualTo(2);
        List<Map<String, Object>> errors = JsonPath.read(r, "$.data.errors");
        assertThat(errors).containsExactly(
            Map.of("key", "c-dir", "reason", "calls.sync.invalidDirection"),
            Map.of("key", "c-future", "reason", "calls.sync.invalidStartedAt"));

        String line = output.getOut().lines().filter(l -> l.contains("Qo'ng'iroqlar sinxroni: qurilma #"))
            .reduce((a, b) -> b).orElseThrow();
        assertThat(line).contains("received=9", "saved=1", "duplicate=1", "skipped=5", "rejected=2",
            "UNKNOWN_CONTACT=1", "BEFORE_SYNC_FROM=1", "UNKNOWN_CONTACT ***" + unknown.substring(9));
        for (String full : List.of(known, unknown, personal, colleague, known.substring(1), unknown.substring(4))) {
            assertThat(line).doesNotContain(full);
        }
    }

    @Test
    void maskPhone_keepsOnlyLastFourDigits() {
        assertThat(CallSyncService.maskPhone("+998 90 045 55 17")).isEqualTo("***5517");
        assertThat(CallSyncService.maskPhone("102")).isEqualTo("***");
        assertThat(CallSyncService.maskPhone("")).isEqualTo("-");
        assertThat(CallSyncService.maskPhone(null)).isEqualTo("-");
        assertThat(CallContactMatcher.digitsPattern("+998900455517")).isEqualTo("%9%0%0%4%5%5%5%1%7%");
    }
}
