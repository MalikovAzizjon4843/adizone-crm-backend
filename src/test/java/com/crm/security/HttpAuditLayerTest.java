package com.crm.security;

import com.crm.audit.AuditRetentionJob;
import com.crm.billing.AccrualService;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.sql.Clob;
import java.sql.ResultSetMetaData;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V99 umumiy HTTP audit qatlami va {@code /api/audit} API:
 * yozuv, dublikat yo'qligi (@Audited + HTTP), maskalash, istisnolar, xato so'rov, 401, eksport,
 * muhim domenlarda changes (to'lov, kassa, xarajat, guruh), filtrlar, facets, retention.
 *
 * <p>Audit yozuvi @Async — har tekshiruv kutadi ({@link #await}). Avvalgi testdan kech kelgan qatorlar
 * xalaqit bermasligi uchun har test o'z noyob belgisi (login, xona raqami, sana oralig'i) bilan qidiradi.
 */
class HttpAuditLayerTest extends Phase5ItBase {

    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    AuditRetentionJob retentionJob;
    @Autowired
    AccrualService accrual;

    // ── yordamchilar ─────────────────────────────────────────────────────

    private List<Map<String, Object>> query(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> {
            ResultSetMetaData md = rs.getMetaData();
            Map<String, Object> m = new HashMap<>();
            for (int c = 1; c <= md.getColumnCount(); c++) {
                Object v = rs.getObject(c);
                if (v instanceof Clob) {
                    v = rs.getString(c);
                }
                m.put(md.getColumnLabel(c).toLowerCase(Locale.ROOT), v);
            }
            return m;
        }, args);
    }

    /** Kamida bitta qator paydo bo'lguncha (≤ 5 s) kutadi; eng yangisi birinchi. */
    private List<Map<String, Object>> await(String where, Object... args) throws InterruptedException {
        String sql = "SELECT * FROM audit_logs WHERE " + where + " ORDER BY id DESC";
        long deadline = System.currentTimeMillis() + 5000;
        List<Map<String, Object>> rows = query(sql, args);
        while (rows.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            rows = query(sql, args);
        }
        assertThat(rows).as("audit: %s", where).isNotEmpty();
        return rows;
    }

    /** Async yozuvlar tugashi uchun qisqa kutish (yo'qligini tekshirishdan oldin). */
    private static void settle() throws InterruptedException {
        Thread.sleep(400);
    }

    private Map<String, JsonNode> changes(Map<String, Object> row) throws Exception {
        Object json = row.get("details_json");
        assertThat(json).as("details_json (changes)").isNotNull();
        Map<String, JsonNode> out = new HashMap<>();
        objectMapper.readTree(json.toString()).get("changes").forEach(c -> out.put(c.get("field").asText(), c));
        return out;
    }

    private static String now(Map<String, JsonNode> changes, String field) {
        JsonNode c = changes.get(field);
        assertThat(c).as("change %s", field).isNotNull();
        JsonNode n = c.get("new");
        return n == null || n.isNull() ? null : n.asText();
    }

    private static int intOf(Object v) {
        return ((Number) v).intValue();
    }

    // ── 1. HTTP yozuvi (@Audited yo'q endpoint) ─────────────────────────

    @Test
    void nonAnnotatedEndpoint_writesHttpRow() throws Exception {
        User admin = newUser(UserRole.ADMIN);
        String room = "R-" + System.nanoTime();
        mvc.perform(post("/api/classrooms").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"roomNumber\":\"" + room + "\",\"capacity\":12}"))
            .andExpect(status().is2xxSuccessful());

        Map<String, Object> r = await("username = ? AND path = '/api/classrooms'", admin.getUsername()).get(0);
        assertThat(r.get("source")).isEqualTo("HTTP");
        assertThat(r.get("module")).isEqualTo("academic");
        assertThat(r.get("action")).isEqualTo("CREATE");
        assertThat(r.get("entity_type")).isEqualTo("Classroom");
        assertThat(r.get("http_method")).isEqualTo("POST");
        assertThat(intOf(r.get("status_code"))).isBetween(200, 299);
        assertThat(r.get("success")).isEqualTo(true);
        assertThat(r.get("user_role")).isEqualTo("ADMIN");
        assertThat(((Number) r.get("user_id")).longValue()).isEqualTo(admin.getId());
        assertThat(((Number) r.get("duration_ms")).longValue()).isGreaterThanOrEqualTo(0L);
        assertThat(r.get("request_summary").toString()).contains(room);
        assertThat(r.get("summary").toString()).startsWith("POST /api/classrooms");
    }

    // ── 2. Xato so'rov: success=false, xato kodi summary'da; 401 — yozilmaydi ─

    @Test
    void failedRequest_successFalse_errorInSummary_401NotRecorded() throws Exception {
        User admin = newUser(UserRole.ADMIN);
        mvc.perform(post("/api/classrooms").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"capacity\":3}"))
            .andExpect(status().isBadRequest());
        Map<String, Object> r = await("username = ? AND path = '/api/classrooms'", admin.getUsername()).get(0);
        assertThat(r.get("success")).isEqualTo(false);
        assertThat(intOf(r.get("status_code"))).isEqualTo(400);
        JsonNode summary = objectMapper.readTree(r.get("request_summary").toString());
        assertThat(summary.get("error").get("status").asInt()).isEqualTo(400);
        assertThat(summary.get("error").get("code").asText()).isEqualTo("validation");
        assertThat(summary.get("error").get("message").asText()).contains("roomNumber");
        assertThat(summary.get("body").get("capacity").asInt()).isEqualTo(3);

        // Ruxsatsiz (403) ham yoziladi
        User teacher = newUser(UserRole.TEACHER);
        mvc.perform(post("/api/classrooms").with(as(teacher)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"roomNumber\":\"x\"}"))
            .andExpect(status().isForbidden());
        Map<String, Object> f = await("username = ? AND path = '/api/classrooms'", teacher.getUsername()).get(0);
        assertThat(intOf(f.get("status_code"))).isEqualTo(403);
        assertThat(f.get("success")).isEqualTo(false);

        // Anonim — 401, yozuv yo'q
        String marker = "anon-" + System.nanoTime();
        mvc.perform(post("/api/classrooms").contentType(MediaType.APPLICATION_JSON)
                .content("{\"roomNumber\":\"" + marker + "\"}"))
            .andExpect(status().isUnauthorized());
        settle();
        assertThat(query("SELECT id FROM audit_logs WHERE status_code = 401")).isEmpty();
    }

    // ── 3. @Audited + HTTP — bitta yozuv, HTTP maydonlari qo'shilgan; parol maskalangan ─

    @Test
    void annotatedEndpoint_singleRow_httpFieldsMerged_passwordMasked() throws Exception {
        User sa = newUser(UserRole.SUPER_ADMIN);
        String login = "aud-" + System.nanoTime();
        mvc.perform(post("/api/users").with(as(sa)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"firstName\":\"Aziz\",\"lastName\":\"Test\",\"username\":\"" + login + "\","
                    + "\"password\":\"Sirli-Parol-777\",\"role\":\"ACCOUNTANT\",\"phone\":\"+998901112233\"}"))
            .andExpect(status().is2xxSuccessful());

        Map<String, Object> r = await("username = ? AND entity_type = 'User' AND action = 'CREATE'",
            sa.getUsername()).get(0);
        assertThat(r.get("source")).isEqualTo("ANNOTATION");
        assertThat(r.get("entity_label")).isEqualTo(login);
        assertThat(r.get("http_method")).isEqualTo("POST");
        assertThat(r.get("path")).isEqualTo("/api/users");
        assertThat(r.get("module")).isEqualTo("users");
        assertThat(r.get("success")).isEqualTo(true);
        assertThat(r.get("status_code")).isNotNull();
        String summary = r.get("request_summary").toString();
        assertThat(summary).contains(login).contains("***").doesNotContain("Sirli-Parol-777");
        Map<String, JsonNode> ch = changes(r);
        assertThat(now(ch, "username")).isEqualTo(login);
        assertThat(now(ch, "role")).isEqualTo("ACCOUNTANT");
        assertThat(ch).doesNotContainKey("password");
        assertThat(r.get("details_json").toString()).doesNotContain("Sirli-Parol-777");

        settle();
        assertThat(query("SELECT id FROM audit_logs WHERE username = ? AND path = '/api/users'", sa.getUsername()))
            .as("dublikat HTTP yozuvi yo'q").hasSize(1);
    }

    // ── 4. Istisnolar ───────────────────────────────────────────────────

    @Test
    void excludedPaths_notRecorded() throws Exception {
        User admin = newUser(UserRole.ADMIN);
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
            .content("{\"refreshToken\":\"bad-token\"}"));
        mvc.perform(post("/api/payments/preview").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
            .content("{}"));
        settle();
        assertThat(query("SELECT id FROM audit_logs WHERE path IN ('/api/auth/refresh', '/api/payments/preview')"))
            .isEmpty();
    }

    // ── 5. Muhim domenlar: changes ─────────────────────────────────────

    @Test
    void payment_changesAndHttpFields() throws Exception {
        Long student = fixtures.student();
        Long group = fixtures.group(fixtures.course(700_000));
        Long sg = fixtures.enrollment(student, group).start(d("15.09.2026")).save();
        accrual.accrueUpTo(sg, d("15.09.2026"));
        Long reg = fixtures.cashRegister(false);

        String body = "{\"studentId\":" + student + ",\"groupId\":" + group + ",\"amount\":700000,"
            + "\"cashRegisterId\":" + reg + ",\"paymentMethod\":\"CASH\"}";
        String resp = mvc.perform(post("/api/payments").with(user("test-accountant").roles("ACCOUNTANT"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        long paymentId = objectMapper.readTree(resp).at("/data/id").asLong();

        List<Map<String, Object>> rows = await("entity_type = 'Payment' AND entity_id = ? AND path = '/api/payments'",
            paymentId);
        Map<String, Object> r = rows.get(0);
        assertThat(r.get("source")).isEqualTo("ANNOTATION");
        assertThat(r.get("module")).isEqualTo("payments");
        assertThat(intOf(r.get("status_code"))).isEqualTo(201);
        Map<String, JsonNode> ch = changes(r);
        assertThat(new java.math.BigDecimal(now(ch, "amount"))).isEqualByComparingTo("700000");
        assertThat(now(ch, "paymentMethod")).isEqualTo("CASH");
        assertThat(now(ch, "receiptNumber")).isNotBlank();
        assertThat(now(ch, "cashRegister")).startsWith("Kassa ");
        assertThat(now(ch, "group")).isNotBlank();

        settle();
        assertThat(query("SELECT id FROM audit_logs WHERE path = '/api/payments'")).hasSize(1);
    }

    @Test
    void cashIncome_andExpense_changes() throws Exception {
        Long reg = fixtures.cashRegister(false);
        mvc.perform(post("/api/cash-registers/{id}/income", reg).with(user("test-accountant").roles("ACCOUNTANT"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":250000,\"paymentMethod\":\"CASH\",\"transactionDate\":\"2026-09-15\","
                    + "\"transactionType\":\"Boshqa kirim\",\"note\":\"izoh-kirim\"}"))
            .andExpect(status().is2xxSuccessful());
        Map<String, Object> in = await("entity_type = 'CashRegister' AND entity_id = ? AND action = 'PAYMENT'",
            reg).get(0);
        assertThat(in.get("entity_label").toString()).startsWith("Kassa ");
        assertThat(in.get("path")).isEqualTo("/api/cash-registers/{id}/income");
        Map<String, JsonNode> ch = changes(in);
        assertThat(new java.math.BigDecimal(now(ch, "amount"))).isEqualByComparingTo("250000");
        assertThat(now(ch, "paymentMethod")).isEqualTo("CASH");
        assertThat(now(ch, "note")).isEqualTo("izoh-kirim");

        mvc.perform(post("/api/expenses").with(user("test-accountant").roles("ACCOUNTANT"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"STATIONERY\",\"title\":\"Qog'oz-aud\",\"amount\":5000,"
                    + "\"expenseDate\":\"2026-09-15\",\"cashRegisterId\":" + reg + "}"))
            .andExpect(status().isCreated());
        Map<String, Object> ex = await("entity_type = 'Expense' AND action = 'CREATE' AND entity_label = ?",
            "Qog'oz-aud").get(0);
        assertThat(ex.get("module")).isEqualTo("expenses");
        assertThat(ex.get("path")).isEqualTo("/api/expenses");
        Map<String, JsonNode> ec = changes(ex);
        assertThat(new java.math.BigDecimal(now(ec, "amount"))).isEqualByComparingTo("5000");
        assertThat(now(ec, "category")).isNotBlank();
        assertThat(now(ec, "cashRegister")).startsWith("Kassa ");
    }

    @Test
    void group_createAndUpdate_changes() throws Exception {
        Long course = fixtures.course(500_000);
        String name = "AudG-" + System.nanoTime() % 1_000_000;
        String resp = mvc.perform(post("/api/groups").with(user("test-admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"groupName\":\"" + name + "\",\"courseId\":" + course
                    + ",\"maxStudents\":15,\"startDate\":\"2026-09-15\"}"))
            .andExpect(status().is2xxSuccessful())
            .andReturn().getResponse().getContentAsString();
        long groupId = objectMapper.readTree(resp).at("/data/id").asLong();

        Map<String, Object> c = await("entity_type = 'Group' AND entity_id = ? AND action = 'CREATE'", groupId).get(0);
        assertThat(c.get("entity_label")).isEqualTo(name);
        assertThat(c.get("module")).isEqualTo("groups");
        Map<String, JsonNode> cc = changes(c);
        assertThat(now(cc, "groupName")).isEqualTo(name);
        assertThat(now(cc, "maxStudents")).isEqualTo("15");

        mvc.perform(put("/api/groups/{id}", groupId).with(user("test-admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"groupName\":\"" + name + "\",\"courseId\":" + course
                    + ",\"maxStudents\":18,\"startDate\":\"2026-09-15\"}"))
            .andExpect(status().is2xxSuccessful());
        Map<String, Object> u = await("entity_type = 'Group' AND entity_id = ? AND action = 'UPDATE'", groupId).get(0);
        assertThat(u.get("path")).isEqualTo("/api/groups/{id}");
        Map<String, JsonNode> uc = changes(u);
        assertThat(uc.get("maxStudents").get("old").asText()).isEqualTo("15");
        assertThat(now(uc, "maxStudents")).isEqualTo("18");
        assertThat(uc).doesNotContainKey("groupName");
    }

    // ── 6. Filtrlar, facets, eksport ────────────────────────────────────

    private void seedJanuary2020() {
        LocalDateTime at = LocalDateTime.of(2020, 1, 10, 12, 0);
        String sql = "INSERT INTO audit_logs (created_at, user_id, username, user_role, action, entity_type, "
            + "entity_id, summary, source, module, http_method, path, status_code, success) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.update(sql, at, 900001L, "flt-a", "ACCOUNTANT", "CREATE", "Payment", 76L, "POST /api/payments — 201",
            "HTTP", "payments", "POST", "/api/payments", 201, true);
        jdbc.update(sql, at.plusMinutes(1), 900002L, "flt-b", "ADMIN", "OTHER", "Payment", 77L,
            "POST /api/payments/{id}/cancel — 409", "HTTP", "payments", "POST", "/api/payments/{id}/cancel", 409, false);
        // Eski (V99 dan oldingi) yozuv: source / module / success — NULL
        jdbc.update(sql, at.plusMinutes(2), 900001L, "flt-a", "ADMIN", "UPDATE", "Student", 5L,
            "O'quvchi tahrirlandi Ali", null, null, null, null, null, null);
        jdbc.update(sql, at.plusMinutes(3), 900003L, "flt-c", "SUPER_ADMIN", "DELETE", "CashTransaction", 5L,
            "DELETE /api/cash-transactions/{id} — 200", "HTTP", "cash", "DELETE", "/api/cash-transactions/{id}",
            200, true);
    }

    private void total(User sa, String query, int expected) throws Exception {
        mvc.perform(get("/api/audit?from=2020-01-01&to=2020-01-31" + query).with(as(sa)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalElements").value(expected));
    }

    @Test
    void filters_multiValue_legacyRowsIncluded() throws Exception {
        seedJanuary2020();
        User sa = newUser(UserRole.SUPER_ADMIN);
        total(sa, "", 4);
        total(sa, "&module=payments", 2);
        total(sa, "&module=students", 1);                       // eski yozuv — entity_type dan
        total(sa, "&module=payments&module=cash", 3);
        total(sa, "&source=HTTP", 3);
        total(sa, "&source=ANNOTATION", 1);                     // NULL = ANNOTATION
        total(sa, "&success=false", 1);
        total(sa, "&success=true", 3);                          // NULL = true
        total(sa, "&httpMethod=POST", 2);
        total(sa, "&httpMethod=POST&httpMethod=DELETE", 3);
        total(sa, "&role=ADMIN", 2);
        total(sa, "&role=ADMIN&role=SUPER_ADMIN", 3);
        total(sa, "&userId=900001", 2);
        total(sa, "&userId=900002&userId=900003", 2);
        total(sa, "&action=OTHER&action=DELETE", 2);
        total(sa, "&statusCode=409", 1);
        total(sa, "&entityType=Payment&entityId=77", 1);
        total(sa, "&q=tahrirlandi", 1);
        total(sa, "&q=/cancel", 1);                              // yo'l bo'yicha
        total(sa, "&module=payments&success=false&role=ADMIN", 1);

        mvc.perform(get("/api/audit?from=2020-01-01&to=2020-01-31&source=ANNOTATION").with(as(sa)))
            .andExpect(jsonPath("$.data.content[0].source").value("ANNOTATION"))
            .andExpect(jsonPath("$.data.content[0].module").value("students"))
            .andExpect(jsonPath("$.data.content[0].success").value(true));

        // To'liq jurnal — faqat SA
        mvc.perform(get("/api/audit").with(as(newUser(UserRole.ADMIN)))).andExpect(status().isForbidden());
        mvc.perform(get("/api/audit-logs").with(as(newUser(UserRole.ADMIN)))).andExpect(status().isForbidden());
    }

    @Test
    void facets_countsPerOption() throws Exception {
        seedJanuary2020();
        User sa = newUser(UserRole.SUPER_ADMIN);
        mvc.perform(get("/api/audit/facets?from=2020-01-01&to=2020-01-31").with(as(sa)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.modules[?(@.value=='payments')].count", contains(2)))
            .andExpect(jsonPath("$.data.modules[?(@.value=='students')].count", contains(1)))
            .andExpect(jsonPath("$.data.modules[?(@.value=='cash')].count", contains(1)))
            .andExpect(jsonPath("$.data.actions[?(@.value=='CREATE')].count", contains(1)))
            .andExpect(jsonPath("$.data.users[?(@.label=='flt-a')].count", contains(2)))
            .andExpect(jsonPath("$.data.roles[?(@.value=='ADMIN')].count", contains(2)))
            .andExpect(jsonPath("$.data.sources[?(@.value=='HTTP')].count", contains(3)))
            .andExpect(jsonPath("$.data.sources[?(@.value=='ANNOTATION')].count", contains(1)))
            .andExpect(jsonPath("$.data.httpMethods[?(@.value=='POST')].count", contains(2)))
            .andExpect(jsonPath("$.data.success[?(@.value=='false')].count", contains(1)))
            .andExpect(jsonPath("$.data.success[?(@.value=='true')].count", contains(3)));

        mvc.perform(get("/api/audit/facets?from=2020-02-01&to=2020-01-01").with(as(sa)))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/audit/facets").with(as(newUser(UserRole.ADMIN)))).andExpect(status().isForbidden());
    }

    @Test
    void export_csvAndXlsx_filtered_andAuditedAsExport() throws Exception {
        seedJanuary2020();
        User sa = newUser(UserRole.SUPER_ADMIN);
        byte[] csv = mvc.perform(get("/api/audit/export?format=csv&from=2020-01-01&to=2020-01-31&module=payments")
                .with(as(sa)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        String text = new String(csv, java.nio.charset.StandardCharsets.UTF_8);
        assertThat(text).startsWith("﻿");
        List<String> lines = text.lines().toList();
        assertThat(lines).hasSize(3);                              // sarlavha + 2 qator
        assertThat(lines.get(0)).contains("Foydalanuvchi").contains("Modul");
        assertThat(text).contains("/api/payments/{id}/cancel").doesNotContain("tahrirlandi");

        byte[] xlsx = mvc.perform(get("/api/audit/export?format=xlsx&from=2020-01-01&to=2020-01-31").with(as(sa)))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(xlsx, 0, 2, java.nio.charset.StandardCharsets.ISO_8859_1)).isEqualTo("PK");
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(xlsx))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(4);
        }

        await("username = ? AND path = '/api/audit/export' AND request_summary LIKE '%xlsx%'", sa.getUsername());
        Map<String, Object> r = await("username = ? AND path = '/api/audit/export' AND request_summary LIKE '%csv%'",
            sa.getUsername()).get(0);
        assertThat(r.get("action")).isEqualTo("EXPORT");
        assertThat(r.get("module")).isEqualTo("audit");
        assertThat(r.get("http_method")).isEqualTo("GET");
        assertThat(r.get("source")).isEqualTo("HTTP");
        assertThat(r.get("request_summary").toString()).contains("payments");

        mvc.perform(get("/api/audit/export").with(as(newUser(UserRole.ADMIN)))).andExpect(status().isForbidden());
    }

    // ── 7. Retention ───────────────────────────────────────────────────

    @Test
    void retention_httpAfter365_annotationRulesUnchanged() {
        LocalDate today = LocalDate.of(2026, 10, 2);
        String sql = "INSERT INTO audit_logs (created_at, action, entity_type, summary, source) VALUES (?, ?, ?, ?, ?)";
        jdbc.update(sql, today.minusDays(400).atTime(12, 0), "CREATE", "Classroom", "ret-http-400", "HTTP");
        jdbc.update(sql, today.minusDays(200).atTime(12, 0), "CREATE", "Classroom", "ret-http-200", "HTTP");
        jdbc.update(sql, today.minusDays(10).atTime(12, 0), "DELETE", "Payment", "ret-http-10", "HTTP");
        jdbc.update(sql, today.minusDays(100).atTime(12, 0), "UPDATE", "Lead", "ret-ann-100", "ANNOTATION");
        jdbc.update(sql, today.minusDays(300).atTime(12, 0), "PAYMENT", "Payment", "ret-ann-300", null);
        jdbc.update(sql, today.minusDays(400).atTime(12, 0), "UPDATE", "Lead", "ret-ann-400", "ANNOTATION");
        jdbc.update(sql, today.minusDays(1500).atTime(12, 0), "CREATE", "Expense", "ret-ann-1500", null);

        retentionJob.purge(today);

        List<String> left = jdbc.queryForList(
            "SELECT summary FROM audit_logs WHERE summary LIKE 'ret-%' ORDER BY summary", String.class);
        // HTTP: 365 kun; oddiy ANNOTATION: 365; moliyaviy ANNOTATION — abadiy; HTTP 200 kunlik — 365 gacha qoladi
        assertThat(left).containsExactly("ret-ann-100", "ret-ann-1500", "ret-ann-300", "ret-http-10", "ret-http-200");
    }

    @Test
    void entityHistory_hidesFailedAttempts() throws Exception {
        LocalDateTime at = LocalDateTime.of(2020, 3, 1, 9, 0);
        String sql = "INSERT INTO audit_logs (created_at, action, entity_type, entity_id, summary, source, success) "
            + "VALUES (?, ?, 'Group', 880088, ?, ?, ?)";
        jdbc.update(sql, at, "UPDATE", "hist-ok", "ANNOTATION", true);
        jdbc.update(sql, at.plusMinutes(1), "UPDATE", "hist-failed", "HTTP", false);
        jdbc.update(sql, at.plusMinutes(2), "OTHER", "hist-http-ok", "HTTP", true);
        mvc.perform(get("/api/audit/entity/Group/880088").with(as(newUser(UserRole.ADMIN))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(2))
            .andExpect(jsonPath("$.data[*].summary", hasItem("hist-ok")))
            .andExpect(jsonPath("$.data[*].summary", hasItem("hist-http-ok")));
    }
}
