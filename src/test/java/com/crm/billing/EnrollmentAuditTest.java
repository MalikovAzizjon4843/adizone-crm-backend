package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.repository.GroupRepository;
import com.crm.repository.StudentRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O'quvchi yozilmasi amallarining audit tafsiloti ({@code EnrollmentAudit}): muzlatish / muzlatishdan chiqarish,
 * guruhdan chiqarish, guruhga qo'shish, ko'chirish, to'lov sanasini o'zgartirish — har birida {@code changes},
 * obyekt nomi "F.I.Sh. — guruh" va {@code entityId} = o'quvchi.
 */
class EnrollmentAuditTest extends AbstractBillingIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired StudentRepository studentRepo;
    @Autowired GroupRepository groupRepo;

    private Long student;
    private Long groupA;
    private Long groupB;
    private String fullName;
    private String nameA;
    private String nameB;

    /** Audit qatori: ustunlar va {@code field -> {old,new}}. */
    private record Row(Map<String, Object> cols, Map<String, JsonNode> changes) {
        Object col(String name) {
            return cols.get(name);
        }

        String old(String field) {
            JsonNode n = changes.get(field).get("old");
            return n == null || n.isNull() ? null : n.asText();
        }

        String now(String field) {
            JsonNode n = changes.get(field).get("new");
            return n == null || n.isNull() ? null : n.asText();
        }
    }

    @BeforeEach
    void seed() {
        Long course = fixtures.course(700_000);
        groupA = fixtures.group(course);
        groupB = fixtures.group(course);
        student = fixtures.student();
        fixtures.enrollment(student, groupA).start(d("01.09.2026")).save();
        inTx(() -> {
            var s = studentRepo.findById(student).orElseThrow();
            fullName = s.getFirstName() + " " + s.getLastName();
            nameA = groupRepo.findById(groupA).orElseThrow().getGroupName();
            nameB = groupRepo.findById(groupB).orElseThrow().getGroupName();
        });
    }

    private void ok(MockHttpServletRequestBuilder req, String json) throws Exception {
        mvc.perform(req.with(user("test-admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().is2xxSuccessful());
    }

    /** {@code n}-chi (1 dan) mos audit yozuvini kutadi (yozuv @Async, commit dan keyin). */
    private Row audit(String action, String entityType, String summaryPrefix) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        List<Map<String, Object>> rows = List.of();
        while (System.currentTimeMillis() < deadline) {
            // getString: H2 da TEXT — CLOB, getObject Clob qaytaradi
            rows = jdbc.query("SELECT entity_id, entity_label, summary, details_json FROM audit_logs "
                    + "WHERE action = ? AND entity_type = ? AND summary LIKE ? ORDER BY id DESC",
                (rs, i) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("entity_id", rs.getLong("entity_id"));
                    m.put("entity_label", rs.getString("entity_label"));
                    m.put("summary", rs.getString("summary"));
                    m.put("details_json", rs.getString("details_json"));
                    return m;
                }, action, entityType, summaryPrefix + "%");
            if (!rows.isEmpty()) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(rows).as("audit %s %s '%s'", action, entityType, summaryPrefix).isNotEmpty();
        Map<String, Object> cols = new HashMap<>();
        rows.get(0).forEach((k, v) -> cols.put(k.toLowerCase(), v));
        Object json = cols.get("details_json");
        assertThat(json).as("details_json (changes) yozilgan").isNotNull();
        Map<String, JsonNode> changes = new HashMap<>();
        objectMapper.readTree(json.toString()).get("changes")
            .forEach(c -> changes.put(c.get("field").asText(), c));
        return new Row(cols, changes);
    }

    private void assertObject(Row row, String expectedLabel) {
        assertThat(((Number) row.col("entity_id")).longValue()).isEqualTo(student);
        assertThat(row.col("entity_label")).isEqualTo(expectedLabel);
    }

    @Test
    void freeze_and_unfreeze_writeChanges() throws Exception {
        ok(post("/api/students/" + student + "/freeze"),
            "{\"groupId\":" + groupA + ",\"freezeDate\":\"2026-09-13\",\"reason\":\"Kasal\",\"note\":\"2 hafta\"}");
        Row f = audit("UPDATE", "Student", "O'quvchi muzlatildi");
        assertObject(f, fullName + " — " + nameA);
        assertThat(f.changes()).containsKeys("studentGroupId", "group", "freezeDate", "reason", "note",
            "refundAmount", "balance", "studentStatus");
        assertThat(f.now("group")).isEqualTo(nameA);
        assertThat(f.now("freezeDate")).isEqualTo("2026-09-13");
        assertThat(f.now("reason")).isEqualTo("Kasal");
        assertThat(f.now("note")).isEqualTo("2 hafta");
        assertThat(f.old("studentStatus")).isEqualTo("ACTIVE");
        assertThat(f.now("studentStatus")).isEqualTo("FROZEN");
        assertThat(f.col("summary").toString()).contains(nameA).contains("13.09.2026");

        ok(post("/api/students/" + student + "/unfreeze"),
            "{\"groupId\":" + groupA + ",\"paymentStartDate\":\"2026-09-15\"}");
        Row u = audit("UPDATE", "Student", "O'quvchi muzlatishdan chiqarildi");
        assertObject(u, fullName + " — " + nameA);
        assertThat(u.changes()).containsKeys("group", "frozenFrom", "freezeReason", "note", "paymentStartDate",
            "balance", "studentStatus");
        assertThat(u.old("frozenFrom")).isEqualTo("2026-09-13");
        assertThat(u.now("frozenFrom")).isNull();
        assertThat(u.old("note")).isEqualTo("2 hafta");
        assertThat(u.now("paymentStartDate")).isEqualTo("2026-09-15");
        assertThat(u.old("studentStatus")).isEqualTo("FROZEN");
        assertThat(u.now("studentStatus")).isEqualTo("ACTIVE");
    }

    @Test
    void removeFromGroup_withReason_writesChanges() throws Exception {
        ok(post("/api/groups/" + groupA + "/remove-student"),
            "{\"studentId\":" + student + ",\"reason\":\"PRICE\",\"reasonCode\":\"PRICE\",\"notes\":\"Qimmat\"}");
        Row r = audit("DELETE", "StudentGroup", "O'quvchi guruhdan chiqarildi");
        assertObject(r, fullName + " — " + nameA);
        assertThat(r.changes()).containsKeys("studentGroupId", "group", "exitDate", "exitReasonCode",
            "exitReasonLabel", "notes", "balance", "studentStatus");
        assertThat(r.now("exitDate")).isEqualTo("2026-09-15");
        assertThat(r.now("exitReasonCode")).isEqualTo("PRICE");
        assertThat(r.now("exitReasonLabel")).isEqualTo("Narx");
        assertThat(r.now("notes")).isEqualTo("Qimmat");
        assertThat(r.now("studentStatus")).isEqualTo("LEFT");
    }

    @Test
    void removeFromGroup_withoutReason_writesChanges() throws Exception {
        ok(delete("/api/groups/" + groupA + "/students/" + student), "{}");
        Row r = audit("DELETE", "StudentGroup", "O'quvchi guruhdan chiqarildi");
        assertObject(r, fullName + " — " + nameA);
        assertThat(r.changes()).containsKeys("group", "exitDate", "exitReasonCode", "balance");
    }

    @Test
    void addToGroup_writesChanges() throws Exception {
        ok(post("/api/groups/students"), "{\"studentId\":" + student + ",\"groupId\":" + groupB
            + ",\"joinDate\":\"2026-09-15\",\"paymentStartDate\":\"2026-09-16\"}");
        Row r = audit("CREATE", "StudentGroup", "O'quvchi guruhga qo'shildi");
        assertObject(r, fullName + " — " + nameB);
        assertThat(r.changes()).containsKeys("studentGroupId", "group", "joinDate", "paymentStartDate", "isTrial");
        assertThat(r.old("group")).isNull();
        assertThat(r.now("group")).isEqualTo(nameB);
        assertThat(r.now("joinDate")).isEqualTo("2026-09-15");
        assertThat(r.now("paymentStartDate")).isEqualTo("2026-09-16");
    }

    @Test
    void transfer_writesFromTo() throws Exception {
        ok(post("/api/students/" + student + "/transfer-group"),
            "{\"fromGroupId\":" + groupA + ",\"toGroupId\":" + groupB + ",\"note\":\"Vaqt\"}");
        Row r = audit("UPDATE", "Student", "O'quvchi boshqa guruhga ko'chirildi");
        assertObject(r, fullName + " — " + nameA + " → " + nameB);
        assertThat(r.changes()).containsKeys("fromStudentGroupId", "studentGroupId", "group", "paymentStartDate",
            "joinDate", "exitDate", "movedBalance", "note");
        assertThat(r.old("group")).isEqualTo(nameA);
        assertThat(r.now("group")).isEqualTo(nameB);
        assertThat(r.now("paymentStartDate")).isNotNull();
    }

    @Test
    void paymentStartDate_writesOldNew() throws Exception {
        ok(patch("/api/students/" + student + "/payment-start-date"),
            "{\"groupId\":" + groupA + ",\"paymentStartDate\":\"2026-10-01\"}");
        Row r = audit("UPDATE", "StudentGroup", "To'lov boshlanish sanasi o'zgartirildi");
        assertObject(r, fullName + " — " + nameA);
        assertThat(r.changes()).containsKeys("studentGroupId", "group", "paymentStartDate");
        assertThat(r.old("paymentStartDate")).isEqualTo("2026-09-01");
        assertThat(r.now("paymentStartDate")).isEqualTo("2026-10-01");
    }
}
