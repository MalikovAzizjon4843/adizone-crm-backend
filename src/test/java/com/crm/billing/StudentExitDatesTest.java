package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.StudentStatus;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Chiqqan / muzlatilgan sana ({@code StudentExitDates}): ro'yxatdagi {@code leftAt}, {@code leftReason},
 * {@code leftGroupName}, {@code frozenAt}, {@code frozenGroupName}; {@code leftFrom/leftTo},
 * {@code frozenFrom/frozenTo} filtrlari (chegaralar KIRADI, teskari — 400); {@code status=LEFT/FROZEN}
 * saralashi; kartalar; "Ketganlar" / "Muzlatilganlar" sahifalari shu qoida bilan.
 */
class StudentExitDatesTest extends AbstractBillingIT {

    @Autowired StudentRepository studentRepo;
    @Autowired StudentGroupRepository sgRepo;
    @Autowired ObjectMapper objectMapper;

    private Long active;            // faol yozilma, chiqmagan
    private Long leftA;             // chiqdi 10.09 (PRICE)
    private Long leftB;             // chiqdi 01.09 (SCHEDULE) va 20.09 (MOVED_AWAY) → 20.09
    private Long closedFrozen;      // muzlatilgan → yakunlangan (closeFrozen): LEFT, 07.09
    private Long leftThenFrozen;    // chiqdi 05.09, keyin boshqa guruh muzlatildi 12.09 → FROZEN, leftAt yo'q
    private Long frozenTwo;         // ikki muzlatilgan: 03.09 va 14.09 → 14.09
    private Long activeWithFrozen;  // faol + muzlatilgan 08.09 → ACTIVE, frozenAt 08.09
    private Long leftNoEnrollment;  // LEFT, yozilmasiz → leftAt yo'q (saralashda oxirida)

    private Long groupLeftB2;
    private Long groupFrozenTwo2;

    @BeforeEach
    void seed() {
        Long course = fixtures.course(700_000);

        active = fixtures.student();
        fixtures.enrollment(active, fixtures.group(course)).start(d("01.09.2026")).save();

        leftA = fixtures.student();
        left(leftA, fixtures.group(course), "10.09.2026", ExitReasonCode.PRICE);
        setStatus(leftA, StudentStatus.LEFT);

        leftB = fixtures.student();
        left(leftB, fixtures.group(course), "01.09.2026", ExitReasonCode.SCHEDULE);
        groupLeftB2 = fixtures.group(course);
        left(leftB, groupLeftB2, "20.09.2026", ExitReasonCode.MOVED_AWAY);
        setStatus(leftB, StudentStatus.LEFT);

        closedFrozen = fixtures.student();
        Long cf = fixtures.enrollment(closedFrozen, fixtures.group(course)).start(d("01.08.2026")).save();
        update(cf, sg -> {
            sg.setIsActive(false);
            sg.setFrozenFrom(null);
            sg.setExitReason("LEFT");
            sg.setExitReasonCode(ExitReasonCode.OTHER);
            sg.setLeaveDate(d("07.09.2026"));
            sg.setExitDate(d("07.09.2026"));
        });
        setStatus(closedFrozen, StudentStatus.LEFT);

        leftThenFrozen = fixtures.student();
        left(leftThenFrozen, fixtures.group(course), "05.09.2026", ExitReasonCode.PRICE);
        frozen(leftThenFrozen, fixtures.group(course), "12.09.2026");
        setStatus(leftThenFrozen, StudentStatus.FROZEN);

        frozenTwo = fixtures.student();
        frozen(frozenTwo, fixtures.group(course), "03.09.2026");
        groupFrozenTwo2 = fixtures.group(course);
        frozen(frozenTwo, groupFrozenTwo2, "14.09.2026");
        setStatus(frozenTwo, StudentStatus.FROZEN);

        activeWithFrozen = fixtures.student();
        fixtures.enrollment(activeWithFrozen, fixtures.group(course)).start(d("01.09.2026")).save();
        frozen(activeWithFrozen, fixtures.group(course), "08.09.2026");

        leftNoEnrollment = fixtures.student();
        setStatus(leftNoEnrollment, StudentStatus.LEFT);
    }

    private void left(Long student, Long group, String date, ExitReasonCode code) {
        Long id = fixtures.enrollment(student, group).start(d("01.08.2026")).save();
        update(id, sg -> {
            sg.setIsActive(false);
            sg.setLeaveDate(d(date));
            sg.setExitDate(d(date));
            sg.setExitReason(code.name());
            sg.setExitReasonCode(code);
        });
    }

    private void frozen(Long student, Long group, String date) {
        Long id = fixtures.enrollment(student, group).start(d("01.08.2026")).save();
        update(id, sg -> {
            sg.setIsActive(false);
            sg.setFrozenFrom(d(date));
            sg.setLeaveDate(d(date));
            sg.setExitDate(d(date));
            sg.setExitReason("FROZEN");
            sg.setExitReasonCode(ExitReasonCode.FROZEN);
        });
    }

    private void update(Long sgId, Consumer<StudentGroup> change) {
        inTx(() -> {
            StudentGroup sg = sgRepo.findById(sgId).orElseThrow();
            change.accept(sg);
            sgRepo.save(sg);
        });
    }

    private void setStatus(Long studentId, StudentStatus status) {
        inTx(() -> {
            Student s = studentRepo.findById(studentId).orElseThrow();
            s.setStatus(status);
            studentRepo.save(s);
        });
    }

    // ── HTTP yordamchilar ───────────────────────────────────────────────

    private JsonNode data(MockHttpServletRequestBuilder req, String... params) throws Exception {
        req = req.with(user("a").roles("ADMIN"));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).get("data");
    }

    private JsonNode list(String... params) throws Exception {
        String[] all = new String[params.length + 2];
        all[0] = "size";
        all[1] = "100";
        System.arraycopy(params, 0, all, 2, params.length);
        return data(get("/api/students"), all);
    }

    private static Set<Long> ids(JsonNode page) {
        Set<Long> out = new HashSet<>();
        page.get("content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private static List<Long> order(JsonNode page) {
        List<Long> out = new ArrayList<>();
        page.get("content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private void badRequest(String url, String... params) throws Exception {
        var req = get(url).with(user("a").roles("ADMIN"));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        mvc.perform(req).andExpect(status().isBadRequest());
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    // ── Testlar ──────────────────────────────────────────────────────────

    @Test
    void response_leftAndFrozenFields_perRule() throws Exception {
        Map<Long, JsonNode> byId = new HashMap<>();
        list().get("content").forEach(n -> byId.put(n.get("id").asLong(), n));

        JsonNode b = byId.get(leftB);
        assertThat(text(b, "leftAt")).isEqualTo("2026-09-20");               // oxirgi chiqish
        assertThat(b.get("leftReason").get("code").asText()).isEqualTo("MOVED_AWAY");
        assertThat(b.get("leftReason").get("label").asText()).isEqualTo(ExitReasonCode.MOVED_AWAY.getLabel());
        assertThat(text(b, "leftGroupName")).isNotNull();
        assertThat(text(b, "frozenAt")).isNull();

        assertThat(text(byId.get(leftA), "leftAt")).isEqualTo("2026-09-10");
        assertThat(byId.get(leftA).get("leftReason").get("code").asText()).isEqualTo("PRICE");
        // closeFrozen: muzlatish yakunlangan — endi chiqish
        assertThat(text(byId.get(closedFrozen), "leftAt")).isEqualTo("2026-09-07");
        assertThat(text(byId.get(closedFrozen), "frozenAt")).isNull();

        // Muzlatish leftAt ga KIRMAYDI; muzlatilgan yozilma ochiq — o'quvchi ketmagan
        JsonNode lf = byId.get(leftThenFrozen);
        assertThat(text(lf, "leftAt")).isNull();
        assertThat(lf.get("leftReason").isNull()).isTrue();
        assertThat(text(lf, "frozenAt")).isEqualTo("2026-09-12");
        assertThat(text(lf, "frozenGroupName")).isNotNull();

        // Bir nechta muzlatilgan — eng kechgisi (o'quvchi FROZEN ga o'tgan kun)
        assertThat(text(byId.get(frozenTwo), "frozenAt")).isEqualTo("2026-09-14");
        assertThat(text(byId.get(activeWithFrozen), "frozenAt")).isEqualTo("2026-09-08");
        assertThat(text(byId.get(activeWithFrozen), "leftAt")).isNull();

        assertThat(text(byId.get(active), "leftAt")).isNull();
        assertThat(text(byId.get(active), "frozenAt")).isNull();
        assertThat(text(byId.get(leftNoEnrollment), "leftAt")).isNull();
    }

    @Test
    void frozenGroupName_isLatestFrozenEnrollmentGroup() throws Exception {
        Map<Long, JsonNode> byId = new HashMap<>();
        list().get("content").forEach(n -> byId.put(n.get("id").asLong(), n));
        String expected = inTx(() -> sgRepo.findByStudentId(frozenTwo).stream()
            .filter(sg -> sg.getGroup().getId().equals(groupFrozenTwo2))
            .findFirst().orElseThrow().getGroup().getGroupName());
        assertThat(text(byId.get(frozenTwo), "frozenGroupName")).isEqualTo(expected);
        String leftGroup = inTx(() -> sgRepo.findByStudentId(leftB).stream()
            .filter(sg -> sg.getGroup().getId().equals(groupLeftB2))
            .findFirst().orElseThrow().getGroup().getGroupName());
        assertThat(text(byId.get(leftB), "leftGroupName")).isEqualTo(leftGroup);
    }

    @Test
    void leftFilter_boundariesInclusive() throws Exception {
        assertThat(ids(list("leftFrom", "2026-09-10", "leftTo", "2026-09-10"))).containsExactly(leftA);
        assertThat(ids(list("leftFrom", "2026-09-07", "leftTo", "2026-09-20")))
            .containsExactlyInAnyOrder(closedFrozen, leftA, leftB);
        // leftB ning 01.09 dagi chiqishi hisobga olinmaydi — o'quvchining sanasi 20.09
        assertThat(ids(list("leftTo", "2026-09-06"))).isEmpty();
        assertThat(ids(list("leftFrom", "2026-09-11"))).containsExactly(leftB);
        assertThat(ids(list("leftTo", "2026-09-07"))).containsExactly(closedFrozen);
        // muzlatilgan (12.09, 05.09 chiqishi bor) hech qachon leftAt bo'yicha chiqmaydi
        assertThat(ids(list("leftFrom", "2026-09-01", "leftTo", "2026-09-30"))).doesNotContain(leftThenFrozen);
        // boshqa filtrlar bilan birga
        assertThat(ids(list("leftFrom", "2026-09-01", "status", "FROZEN"))).isEmpty();
    }

    @Test
    void frozenFilter_boundariesInclusive_andWithStatus() throws Exception {
        assertThat(ids(list("frozenFrom", "2026-09-12", "frozenTo", "2026-09-12"))).containsExactly(leftThenFrozen);
        assertThat(ids(list("frozenFrom", "2026-09-08", "frozenTo", "2026-09-14")))
            .containsExactlyInAnyOrder(activeWithFrozen, leftThenFrozen, frozenTwo);
        // frozenTwo ning sanasi 14.09 (03.09 emas)
        assertThat(ids(list("frozenTo", "2026-09-07"))).isEmpty();
        assertThat(ids(list("frozenFrom", "2026-09-14"))).containsExactly(frozenTwo);
        assertThat(ids(list("frozenFrom", "2026-09-01", "status", "FROZEN")))
            .containsExactlyInAnyOrder(leftThenFrozen, frozenTwo);
    }

    @Test
    void invertedRanges_400_everywhere() throws Exception {
        badRequest("/api/students", "leftFrom", "2026-09-10", "leftTo", "2026-09-09");
        badRequest("/api/students", "frozenFrom", "2026-09-10", "frozenTo", "2026-09-09");
        badRequest("/api/students/stats", "leftFrom", "2026-09-10", "leftTo", "2026-09-09");
        badRequest("/api/students/stats", "frozenFrom", "2026-09-10", "frozenTo", "2026-09-09");
        badRequest("/api/students/left", "leftFrom", "2026-09-10", "leftTo", "2026-09-09");
        badRequest("/api/students/frozen", "frozenFrom", "2026-09-10", "frozenTo", "2026-09-09");
    }

    @Test
    void sort_statusLeft_byLeftAtDesc_nullsLast_andPaged() throws Exception {
        assertThat(order(list("status", "LEFT"))).containsExactly(leftB, leftA, closedFrozen, leftNoEnrollment);

        JsonNode p0 = data(get("/api/students"), "status", "LEFT", "size", "2", "page", "0");
        JsonNode p1 = data(get("/api/students"), "status", "LEFT", "size", "2", "page", "1");
        assertThat(order(p0)).containsExactly(leftB, leftA);
        assertThat(order(p1)).containsExactly(closedFrozen, leftNoEnrollment);
        assertThat(p0.get("totalElements").asLong()).isEqualTo(4);
    }

    @Test
    void sort_statusFrozen_byFrozenAtDesc() throws Exception {
        assertThat(order(list("status", "FROZEN"))).containsExactly(frozenTwo, leftThenFrozen);
        assertThat(order(list("status", "FROZEN", "frozenFrom", "2026-09-12"))).containsExactly(frozenTwo, leftThenFrozen);
    }

    @Test
    void stats_withSameFilters() throws Exception {
        JsonNode left = data(get("/api/students/stats"), "leftFrom", "2026-09-07", "leftTo", "2026-09-10");
        assertThat(left.get("total").asLong()).isEqualTo(2);
        assertThat(left.get("left").asLong()).isEqualTo(2);
        assertThat(left.get("frozen").asLong()).isZero();
        assertThat(left.get("active").asLong()).isZero();

        JsonNode frozen = data(get("/api/students/stats"), "frozenFrom", "2026-09-08", "frozenTo", "2026-09-14");
        assertThat(frozen.get("total").asLong()).isEqualTo(3);
        assertThat(frozen.get("frozen").asLong()).isEqualTo(2);
        assertThat(frozen.get("active").asLong()).isEqualTo(1);   // faol + boshqa guruhi muzlatilgan
        assertThat(frozen.get("left").asLong()).isZero();

        // ro'yxat bilan bir xil
        assertThat(ids(list("frozenFrom", "2026-09-08", "frozenTo", "2026-09-14"))).hasSize(3);
    }

    @Test
    void leftAndFrozenPages_sameRule_andFilters() throws Exception {
        JsonNode leftPage = data(get("/api/students/left"), "leftFrom", "2026-09-07", "leftTo", "2026-09-10");
        List<Long> leftIds = new ArrayList<>();
        leftPage.forEach(n -> leftIds.add(n.get("id").asLong()));
        assertThat(leftIds).containsExactly(leftA, closedFrozen);
        leftPage.forEach(n -> assertThat(LocalDate.parse(n.get("leaveDate").asText()))
            .isAfterOrEqualTo(d("07.09.2026")).isBeforeOrEqualTo(d("10.09.2026")));

        Map<Long, String> leaveDates = new HashMap<>();
        data(get("/api/students/left")).forEach(n -> leaveDates.put(n.get("id").asLong(), text(n, "leaveDate")));
        assertThat(leaveDates.get(leftB)).isEqualTo("2026-09-20");

        JsonNode frozenPage = data(get("/api/students/frozen"), "frozenFrom", "2026-09-12", "frozenTo", "2026-09-14");
        List<Long> frozenIds = new ArrayList<>();
        frozenPage.forEach(n -> frozenIds.add(n.get("studentId").asLong()));
        assertThat(frozenIds).containsExactly(frozenTwo, leftThenFrozen);
        assertThat(frozenPage.get(0).get("frozenDate").asText()).isEqualTo("2026-09-14");

        // sahifa sanasi = ro'yxatdagi frozenAt
        Map<Long, String> frozenAt = new HashMap<>();
        list().get("content").forEach(n -> frozenAt.put(n.get("id").asLong(), text(n, "frozenAt")));
        data(get("/api/students/frozen")).forEach(n ->
            assertThat(text(n, "frozenDate")).isEqualTo(frozenAt.get(n.get("studentId").asLong())));
    }

    @Test
    void realFreezeFlow_setsFrozenAt() throws Exception {
        Long course = fixtures.course(700_000);
        Long s = fixtures.student();
        Long g = fixtures.group(course);
        fixtures.enrollment(s, g).start(d("01.09.2026")).save();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/students/" + s + "/freeze").with(user("a").roles("ADMIN"))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"groupId\":" + g + ",\"freezeDate\":\"2026-09-13\"}"))
            .andExpect(status().isOk());
        assertThat(ids(list("status", "FROZEN", "frozenFrom", "2026-09-13", "frozenTo", "2026-09-13")))
            .containsExactly(s);
    }
}
