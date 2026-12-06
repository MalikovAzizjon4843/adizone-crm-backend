package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.StudentStatus;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TASK 4: "o'quvchi bo'lgan sana" ({@code StudentSince}) — birinchi sinov bo'lmagan yozilma / sinovdan o'tgan kun
 * (qaysi biri erta), yo'q bo'lsa {@code created_at}; ro'yxatdagi {@code studentSince}, {@code sinceFrom/sinceTo}
 * filtri (chegaralar KIRADI) va holat kartalari shu filtr bilan.
 */
class StudentSinceTest extends AbstractBillingIT {

    @Autowired StudentRepository studentRepo;
    @Autowired StudentGroupRepository sgRepo;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired jakarta.persistence.EntityManager entityManager;

    private Long paidDirect;       // to'lovli yozilma 01.09
    private Long trialConverted;   // sinov 05.09 → to'lovli 10.09; yana to'lovli 20.09
    private Long trialOnly;        // hali sinovda; created_at 03.09
    private Long noEnrollment;     // yozilmasiz; created_at 15.08 23:30
    private Long closedTrialThenPaid;  // yopilgan sinov 01.08 (hisobga kirmaydi), to'lovli 12.09
    private Long leftPaid;         // LEFT, to'lovli 30.09

    @BeforeEach
    void seed() {
        Long course = fixtures.course(700_000);

        paidDirect = fixtures.student();
        fixtures.enrollment(paidDirect, fixtures.group(course)).start(d("01.09.2026")).save();

        trialConverted = fixtures.student();
        Long sg = fixtures.enrollment(trialConverted, fixtures.group(course)).start(d("05.09.2026")).trial().save();
        inTx(() -> {
            StudentGroup e = sgRepo.findById(sg).orElseThrow();
            e.setIsTrial(false);
            e.setTrialConvertedAt(d("10.09.2026"));
            sgRepo.save(e);
        });
        fixtures.enrollment(trialConverted, fixtures.group(course)).start(d("20.09.2026")).save();

        trialOnly = fixtures.student();
        fixtures.enrollment(trialOnly, fixtures.group(course)).start(d("03.09.2026")).trial().save();
        createdAt(trialOnly, LocalDateTime.of(2026, 9, 3, 8, 0));

        noEnrollment = fixtures.student();
        createdAt(noEnrollment, LocalDateTime.of(2026, 8, 15, 23, 30));

        closedTrialThenPaid = fixtures.student();
        Long closed = fixtures.enrollment(closedTrialThenPaid, fixtures.group(course)).start(d("01.08.2026")).trial().save();
        inTx(() -> {
            StudentGroup e = sgRepo.findById(closed).orElseThrow();
            e.setIsActive(false);
            e.setLeaveDate(d("08.08.2026"));
            sgRepo.save(e);
        });
        fixtures.enrollment(closedTrialThenPaid, fixtures.group(course)).start(d("12.09.2026")).save();

        leftPaid = fixtures.student();
        fixtures.enrollment(leftPaid, fixtures.group(course)).start(d("30.09.2026")).save();
        inTx(() -> {
            Student s = studentRepo.findById(leftPaid).orElseThrow();
            s.setStatus(StudentStatus.LEFT);
            studentRepo.save(s);
        });
    }

    private void createdAt(Long studentId, LocalDateTime at) {
        jdbc.update("UPDATE students SET created_at = ? WHERE id = ?", at, studentId);
    }

    private JsonNode list(String... params) throws Exception {
        var req = get("/api/students").param("size", "100").with(user("a").roles("ADMIN"));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).get("data");
    }

    private Set<Long> ids(JsonNode page) {
        Set<Long> out = new HashSet<>();
        page.get("content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private JsonNode stats(String... params) throws Exception {
        var req = get("/api/students/stats").with(user("a").roles("ADMIN"));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).get("data");
    }

    @Test
    void studentSince_computedPerRule_inListResponse() throws Exception {
        Map<Long, String> since = new HashMap<>();
        list().get("content").forEach(n -> since.put(n.get("id").asLong(), n.get("studentSince").asText()));

        assertThat(since.get(paidDirect)).isEqualTo("2026-09-01");
        assertThat(since.get(trialConverted)).isEqualTo("2026-09-10");      // sinovdan o'tgan kun < keyingi yozilma
        assertThat(since.get(trialOnly)).isEqualTo("2026-09-03");           // to'lovli yo'q → created_at
        assertThat(since.get(noEnrollment)).isEqualTo("2026-08-15");        // vaqt emas, sana
        assertThat(since.get(closedTrialThenPaid)).isEqualTo("2026-09-12"); // sinov (01.08) hisobga kirmaydi
        assertThat(since.get(leftPaid)).isEqualTo("2026-09-30");
    }

    @Test
    void sinceFilter_boundariesInclusive_andCombinesWithOtherFilters() throws Exception {
        // Aniq bir kun: ikkala chegara ham kiradi
        assertThat(ids(list("sinceFrom", "2026-09-10", "sinceTo", "2026-09-10"))).containsExactly(trialConverted);
        // [01.09; 12.09] — 01.09 va 12.09 chegarada
        assertThat(ids(list("sinceFrom", "2026-09-01", "sinceTo", "2026-09-12")))
            .containsExactlyInAnyOrder(paidDirect, trialOnly, trialConverted, closedTrialThenPaid);
        // created_at chegarasi: 15.08 23:30 — sinceTo=15.08 da KIRADI, sinceFrom=16.08 da kirmaydi
        assertThat(ids(list("sinceTo", "2026-08-15"))).containsExactly(noEnrollment);
        assertThat(ids(list("sinceFrom", "2026-08-16"))).doesNotContain(noEnrollment);
        // Faqat pastki chegara
        assertThat(ids(list("sinceFrom", "2026-09-13"))).containsExactly(leftPaid);
        // Boshqa filtr bilan birga (VA): holat
        assertThat(ids(list("sinceFrom", "2026-09-01", "status", "LEFT"))).containsExactly(leftPaid);
        // "Sinovda" kartasi: ACTIVE + ochiq sinov
        assertThat(ids(list("sinceFrom", "2026-09-01", "sinceTo", "2026-09-30", "status", "ACTIVE", "trial", "true")))
            .containsExactly(trialOnly);
        // 01.08 — yopilgan sinov sanasi; o'quvchi bu kunga tushmaydi
        assertThat(ids(list("sinceFrom", "2026-08-01", "sinceTo", "2026-08-01"))).isEmpty();

        mvc.perform(get("/api/students").param("sinceFrom", "2026-09-10").param("sinceTo", "2026-09-01")
                .with(user("a").roles("ADMIN")))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/students").param("sinceFrom", "10.09.2026").with(user("a").roles("ADMIN")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void statusCards_respectSinceFilter() throws Exception {
        JsonNode all = stats();
        assertThat(all.get("total").asLong()).isEqualTo(6);

        // [01.09; 30.09]: paidDirect, trialConverted, closedTrialThenPaid (faol), trialOnly (sinovda), leftPaid (LEFT)
        JsonNode sep = stats("sinceFrom", "2026-09-01", "sinceTo", "2026-09-30");
        assertThat(sep.get("total").asLong()).isEqualTo(5);
        assertThat(sep.get("active").asLong()).isEqualTo(3);
        assertThat(sep.get("trial").asLong()).isEqualTo(1);
        assertThat(sep.get("left").asLong()).isEqualTo(1);
        assertThat(sep.get("trialOverdue").asLong()).isEqualTo(1);      // sinov 03.09 < bugun (15.09.2026)
        long sum = 0;
        for (String k : new String[]{"active", "trial", "frozen", "left", "suspended", "graduated", "finished", "archived"}) {
            sum += sep.get(k).asLong();
        }
        assertThat(sum).isEqualTo(sep.get("total").asLong());

        JsonNode aug = stats("sinceTo", "2026-08-31");
        assertThat(aug.get("total").asLong()).isEqualTo(1);
        assertThat(aug.get("active").asLong()).isEqualTo(1);            // noEnrollment — ACTIVE, sinovsiz
        assertThat(aug.get("trial").asLong()).isZero();

        // Ro'yxat bilan bir xil ta'rif
        assertThat(list("sinceFrom", "2026-09-01", "sinceTo", "2026-09-30", "status", "ACTIVE", "trial", "false")
            .get("totalElements").asLong()).isEqualTo(sep.get("active").asLong());

        mvc.perform(get("/api/students/stats").param("sinceFrom", "2026-09-30").param("sinceTo", "2026-09-01")
                .with(user("a").roles("ADMIN")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void sinceRule_singlePlace_matchesManualComputation() {
        // Qoida: yozilmasi to'lovli bo'lgan kunlarning minimumi — Java'da qo'lda hisoblab, bazadagi ifoda bilan solishtiramiz
        Map<Long, LocalDate> manual = new HashMap<>();
        inTx(() -> {
            for (StudentGroup e : sgRepo.findAll()) {
                LocalDate paid = Boolean.TRUE.equals(e.getIsTrial()) ? null
                    : e.getTrialConvertedAt() != null ? e.getTrialConvertedAt() : e.getJoinDate();
                if (paid != null) {
                    manual.merge(e.getStudent().getId(), paid, (a, b) -> a.isBefore(b) ? a : b);
                }
            }
        });
        Map<Long, LocalDate> db = inTx(() -> com.crm.service.StudentSince.load(
            entityManager, studentRepo.findAll()));
        manual.forEach((id, date) -> assertThat(db.get(id)).as("student " + id).isEqualTo(date));
        assertThat(db.get(noEnrollment)).isEqualTo(LocalDate.of(2026, 8, 15));
    }
}
