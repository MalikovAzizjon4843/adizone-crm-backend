package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.TaskType;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.TaskRepository;
import com.crm.service.LeadStageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V102: HR rad etish sabablari (seed / migratsiya, voronka ichida nom noyobligi), vazifalar ro'yxati va
 * hisoblagichlarining voronka filtri, {@code /api/utm-links} da {@code leadsSales} / {@code leadsHr}.
 */
class LeadPipelineV102Test extends Phase5ItBase {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final List<String> HR_NAMES = List.of("Nomzod mos kelmadi", "Javob bermadi / bog'lanib bo'lmadi",
        "Boshqa ish topdi", "Maosh/shart to'g'ri kelmadi", "Boshqa");

    @Autowired LeadRepository leadRepository;
    @Autowired LeadPipelineRepository pipelineRepository;
    @Autowired LeadRejectReasonRepository reasonRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired LeadStageService leadStageService;
    @Autowired ObjectMapper objectMapper;
    @Autowired EntityManagerFactory entityManagerFactory;

    private User admin;
    private User head;
    private User sm;
    private Long salesId;
    private Long hrId;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        head = newUser(UserRole.SALES_HEAD);
        sm = newUser(UserRole.SALES_MANAGER);
        salesId = pipelineRepository.findByCode(LeadPipeline.SALES).orElseThrow().getId();
        hrId = pipelineRepository.findByCode(LeadPipeline.HR).orElseThrow().getId();
        leadStageService.invalidate();
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Long lead(String status, User assignee) {
        return lead(status, assignee, null, null, null);
    }

    private Long lead(String status, User assignee, String utmSource, String utmMedium, String utmCampaign) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("V102 " + SEQ.incrementAndGet())
            .phone("+99891" + String.format("%07d", 3_000_000 + SEQ.incrementAndGet())).status(status)
            .source("WEBSITE")
            .utmSource(utmSource).utmMedium(utmMedium).utmCampaign(utmCampaign)
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private Long task(Long leadId, User assignee, LocalDateTime dueAt) {
        return inTx(() -> taskRepository.save(Task.builder()
            .title("V102 vazifa " + SEQ.incrementAndGet())
            .type(TaskType.CALL)
            .status(TaskStatus.OPEN)
            .dueAt(dueAt)
            .allDay(false)
            .assignedTo(userRepository.findById(assignee.getId()).orElseThrow())
            .lead(leadId != null ? leadRepository.findById(leadId).orElseThrow() : null)
            .build()).getId());
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode getOk(User as, String url, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get(url).with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return json(mvc.perform(req).andExpect(status().isOk())).get("data");
    }

    private List<Long> taskIds(User as, String url, String... params) throws Exception {
        List<Long> out = new ArrayList<>();
        getOk(as, url, params).get("content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private List<String> reasonNames(User as, Long pipelineId) throws Exception {
        List<String> out = new ArrayList<>();
        getOk(as, "/api/leads/reject-reasons", "pipelineId", pipelineId.toString())
            .forEach(n -> out.add(n.get("name").asText()));
        return out;
    }

    private ResultActions postReason(String body) throws Exception {
        return mvc.perform(post("/api/leads/reject-reasons").with(as(admin))
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ── 2) HR rad etish sabablari ───────────────────────────────────────

    @Test
    void hrRejectReasons_seededInHr_salesReasonsBoundToSales_hiddenFromEachOther() throws Exception {
        Map<String, LeadRejectReason> hr = new HashMap<>();
        inTx(() -> reasonRepository.findAll()).stream()
            .filter(r -> hrId.equals(r.getPipelineId()) && HR_NAMES.contains(r.getName()))
            .forEach(r -> hr.put(r.getName(), r));
        assertThat(hr.keySet()).containsExactlyInAnyOrderElementsOf(HR_NAMES);
        assertThat(hr.get("Boshqa").getRequiresComment()).isTrue();
        assertThat(hr.get("Nomzod mos kelmadi").getRequiresComment()).isFalse();
        // V95 dagi sotuv sabablari endi SALES niki (migratsiya ham, seed ham)
        assertThat(inTx(() -> reasonRepository.findAll()).stream()
            .filter(r -> List.of("O'qishga kirgan", "Lokatsiya to'g'ri kelmadi").contains(r.getName())))
            .isNotEmpty()
            .allMatch(r -> salesId.equals(r.getPipelineId()));

        assertThat(reasonNames(head, hrId)).containsAll(HR_NAMES)
            .doesNotContain("O'qishga kirgan", "Lokatsiya to'g'ri kelmadi");
        assertThat(reasonNames(head, salesId)).contains("O'qishga kirgan")
            .doesNotContain("Nomzod mos kelmadi", "Boshqa ish topdi");

        // HR "Boshqa" — izoh majburiy; sotuv sababi HR lidiga — 400
        Long vacancy = lead("VAKANSIYA", null);
        Long other = hr.get("Boshqa").getId();
        mvc.perform(patch("/api/leads/" + vacancy + "/status").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"HR_REJECTED\",\"rejectReasonId\":" + other + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectComment.required"));
        Long salesReason = inTx(() -> reasonRepository.findAll()).stream()
            .filter(r -> "O'qishga kirgan".equals(r.getName())).findFirst().orElseThrow().getId();
        mvc.perform(patch("/api/leads/" + vacancy + "/status").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"HR_REJECTED\",\"rejectReasonId\":" + salesReason + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.pipelineMismatch"));
        mvc.perform(patch("/api/leads/" + vacancy + "/status").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"HR_REJECTED\",\"rejectReasonId\":" + other
                    + ",\"rejectComment\":\"Chet elga ketdi\"}"))
            .andExpect(status().isOk());
    }

    @Test
    void rejectReasonName_uniqueWithinPipeline_nullPipelineOverlapsAll() throws Exception {
        String name = "Takror " + System.nanoTime();
        postReason("{\"name\":\"" + name + "\",\"pipelineId\":" + salesId + "}").andExpect(status().isCreated());
        long hrReason = json(postReason("{\"name\":\"" + name.toUpperCase() + "\",\"pipelineId\":" + hrId + "}")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        postReason("{\"name\":\"" + name + "\",\"pipelineId\":" + hrId + "}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.duplicate"));
        // voronkasiz (hammasi uchun) — har ikkisi bilan kesishadi
        postReason("{\"name\":\"" + name + "\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.duplicate"));
        // HR dagisini SALES ga ko'chirish / voronkasiz qilish — takror
        mvc.perform(patch("/api/leads/reject-reasons/" + hrReason).with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"pipelineId\":" + salesId + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.duplicate"));
        mvc.perform(patch("/api/leads/reject-reasons/" + hrReason).with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"clearPipeline\":true}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.duplicate"));
        // boshqa nom bilan — mumkin
        mvc.perform(patch("/api/leads/reject-reasons/" + hrReason).with(as(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + " HR\",\"clearPipeline\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.pipelineId").isEmpty());
    }

    /** V102 qayta bajarilsa — o'zgarish yo'q; admin ataylab voronkasiz qilgan sabab qayta SALES ga bog'lanmaydi. */
    @Test
    void v102_onPostgres_idempotent_keepsAdminNullPipeline() throws Exception {
        Assumptions.assumeTrue(isPostgres(), "faqat pgtest (PostgreSQL)");
        Long hrCount = jdbc.queryForObject("SELECT count(*) FROM lead_reject_reasons WHERE pipeline_id = ?",
            Long.class, hrId);
        Long anySales = jdbc.queryForObject("SELECT min(id) FROM lead_reject_reasons WHERE pipeline_id = ?",
            Long.class, salesId);
        assertThat(anySales).isNotNull();
        jdbc.update("UPDATE lead_reject_reasons SET pipeline_id = NULL WHERE id = ?", anySales);
        try {
            runScript("db/migration/V102__hr_reject_reasons.sql");
            runScript("db/migration/V102__hr_reject_reasons.sql");
            assertThat(jdbc.queryForObject("SELECT pipeline_id FROM lead_reject_reasons WHERE id = ?",
                Long.class, anySales)).isNull();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM lead_reject_reasons WHERE pipeline_id = ?",
                Long.class, hrId)).isEqualTo(hrCount);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_class WHERE relname IN "
                + "('ux_lead_reject_reasons_pipeline_name')", Long.class)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_class WHERE relname IN "
                + "('ux_lead_reject_reasons_name')", Long.class)).isZero();
        } finally {
            jdbc.update("UPDATE lead_reject_reasons SET pipeline_id = ? WHERE id = ?", salesId, anySales);
        }
        // Diagnoz skripti (faqat o'qiydi) sintaktik to'g'ri va bajariladi
        String diag = java.nio.file.Files.readString(java.nio.file.Path.of("docs", "ops", "v102-hr-reasons-diag.sql"),
            StandardCharsets.UTF_8);
        jdbc.execute((ConnectionCallback<Void>) c -> {
            try (var st = c.createStatement()) {
                st.execute(diag);
            }
            return null;
        });
    }

    private void runScript(String path) {
        jdbc.execute((ConnectionCallback<Void>) c -> {
            ScriptUtils.executeSqlScript(c, new EncodedResource(new ClassPathResource(path), StandardCharsets.UTF_8),
                false, false, ScriptUtils.DEFAULT_COMMENT_PREFIX, ScriptUtils.EOF_STATEMENT_SEPARATOR,
                ScriptUtils.DEFAULT_BLOCK_COMMENT_START_DELIMITER, ScriptUtils.DEFAULT_BLOCK_COMMENT_END_DELIMITER);
            return null;
        });
    }

    // ── 3) Vazifalar: voronka filtri ────────────────────────────────────

    @Test
    void tasks_pipelineFilter_list_my_stats() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Long sale = lead("NEW", head);
        Long vacancy = lead("VAKANSIYA", head);
        lead("VAKANSIYA", head);                                   // HR, vazifasiz
        Long saleTask = task(sale, head, now.minusDays(1));        // muddati o'tgan
        Long vacancyTask = task(vacancy, head, now.plusDays(3));   // kelajak
        Long freeTask = task(null, head, now.plusDays(5));         // lidsiz

        // Standart va "all" — avvalgidek hammasi (ADMIN uchun yashirin voronka yo'q)
        assertThat(taskIds(admin, "/api/tasks")).containsExactlyInAnyOrder(saleTask, vacancyTask, freeTask);
        assertThat(taskIds(admin, "/api/tasks", "pipelineId", "all"))
            .containsExactlyInAnyOrder(saleTask, vacancyTask, freeTask);
        // Voronka — faqat shu voronka lidlari, lidsiz yo'q; id yoki kod
        assertThat(taskIds(admin, "/api/tasks", "pipelineId", hrId.toString())).containsExactly(vacancyTask);
        assertThat(taskIds(admin, "/api/tasks", "pipelineId", "sales")).containsExactly(saleTask);
        assertThat(taskIds(head, "/api/tasks/my", "pipelineId", hrId.toString())).containsExactly(vacancyTask);
        assertThat(taskIds(head, "/api/tasks/my", "filter", "overdue", "pipelineId", salesId.toString()))
            .containsExactly(saleTask);
        assertThat(taskIds(head, "/api/tasks/my", "filter", "overdue", "pipelineId", hrId.toString())).isEmpty();
        assertThat(taskIds(head, "/api/tasks/my")).containsExactlyInAnyOrder(saleTask, vacancyTask, freeTask);
        mvc.perform(get("/api/tasks").param("pipelineId", "999999").with(as(admin)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadPipeline.notFound"));

        JsonNode all = getOk(admin, "/api/tasks/stats");
        assertThat(all.get("overdue").asLong() + all.get("today").asLong() + all.get("upcoming").asLong()).isEqualTo(3);
        assertThat(all.get("noTask").asLong()).isEqualTo(1);
        JsonNode hr = getOk(admin, "/api/tasks/stats", "pipelineId", hrId.toString());
        assertThat(hr.get("overdue").asLong()).isZero();
        assertThat(hr.get("today").asLong() + hr.get("upcoming").asLong()).isEqualTo(1);
        assertThat(hr.get("noTask").asLong()).isEqualTo(1);
        assertThat(hr.get("byUser")).singleElement().satisfies(u -> {
            assertThat(u.get("userId").asLong()).isEqualTo(head.getId());
            assertThat(u.get("totalOpen").asLong()).isEqualTo(1);
            assertThat(u.get("name").asText()).isEqualTo("Test SALES_HEAD");
        });
        JsonNode sales = getOk(admin, "/api/tasks/stats", "pipelineId", salesId.toString());
        assertThat(sales.get("overdue").asLong()).isEqualTo(1);
        assertThat(sales.get("today").asLong() + sales.get("upcoming").asLong()).isZero();
        assertThat(sales.get("noTask").asLong()).isZero();
    }

    /** SALES_MANAGER: HR standart yashirin — vazifalari ham chiqmaydi; HR so'rovi — 404 (LeadScope bilan bir xil). */
    @Test
    void tasks_salesManager_hiddenPipelineExcluded_explicitHr404() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Long ownSale = lead("NEW", sm);
        Long ownVacancy = lead("VAKANSIYA", sm);
        Long saleTask = task(ownSale, sm, now.plusDays(2));
        task(ownVacancy, sm, now.minusHours(2));
        Long freeTask = task(null, sm, now.plusDays(4));

        assertThat(taskIds(sm, "/api/tasks")).containsExactlyInAnyOrder(saleTask, freeTask);
        assertThat(taskIds(sm, "/api/tasks/my")).containsExactlyInAnyOrder(saleTask, freeTask);
        assertThat(taskIds(sm, "/api/tasks", "pipelineId", salesId.toString())).containsExactly(saleTask);
        mvc.perform(get("/api/tasks").param("pipelineId", hrId.toString()).with(as(sm)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("leadPipeline.notFound"));
        mvc.perform(get("/api/tasks/stats").param("pipelineId", "HR").with(as(sm)))
            .andExpect(status().isNotFound());
        JsonNode stats = getOk(sm, "/api/tasks/stats");
        assertThat(stats.get("overdue").asLong()).as("HR lid vazifasi (muddati o'tgan) sanalmaydi").isZero();
        assertThat(stats.get("today").asLong() + stats.get("upcoming").asLong()).isEqualTo(2);
        assertThat(stats.get("byUser")).isEmpty();
        // ADMIN (HR ko'rinadi) — hammasi
        assertThat(getOk(admin, "/api/tasks/stats").get("overdue").asLong()).isEqualTo(1);
    }

    // ── 5) UTM havolalar: voronka bo'yicha lidlar ───────────────────────

    @Test
    void utmLinks_leadsSplitBySalesAndHr() throws Exception {
        String campaign = "v102-" + System.nanoTime();
        long id = json(mvc.perform(post("/api/utm-links").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"V102\",\"baseUrl\":\"https://adizone.uz/\",\"utmSource\":\"facebook\","
                    + "\"utmMedium\":\"cpc\",\"utmCampaign\":\"" + campaign + "\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.leads").value(0))
            .andExpect(jsonPath("$.data.leadsSales").value(0))
            .andExpect(jsonPath("$.data.leadsHr").value(0))).at("/data/id").asLong();
        lead("NEW", null, "facebook", "cpc", campaign);
        lead("REJECTED", null, "FaceBook", "cpc", campaign.toUpperCase());   // registrsiz — shu havola
        lead("VAKANSIYA", null, "facebook", "cpc", campaign);
        lead("NEW", null, "facebook", "cpc", campaign + "-boshqa");           // boshqa havola

        mvc.perform(get("/api/utm-links/" + id).with(as(head)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.leads").value(3))
            .andExpect(jsonPath("$.data.leadsSales").value(2))
            .andExpect(jsonPath("$.data.leadsHr").value(1));
        JsonNode row = null;
        for (JsonNode n : getOk(head, "/api/utm-links")) {
            if (n.get("id").asLong() == id) {
                row = n;
            }
        }
        assertThat(row).isNotNull();
        assertThat(row.get("leads").asLong()).isEqualTo(3);
        assertThat(row.get("leadsSales").asLong()).isEqualTo(2);
        assertThat(row.get("leadsHr").asLong()).isEqualTo(1);
    }

    // ── TaskResponse.leadPipelineCode ───────────────────────────────────

    /** Vazifa ro'yxatidagi bazaga so'rovlar soni (Hibernate statistikasi vaqtincha yoqiladi). */
    private long statements(User as, String url, String... params) throws Exception {
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            stats.clear();
            getOk(as, url, params);
            return stats.getPrepareStatementCount();
        } finally {
            stats.setStatisticsEnabled(enabled);
        }
    }

    @Test
    void taskResponse_leadPipelineCode_fromLeadStage_noNPlusOne() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        User owner = newUser(UserRole.SALES_MANAGER);
        Long saleTask = task(lead("NEW", owner), owner, now.plusDays(1));
        Long vacancyTask = task(lead("VAKANSIYA", owner), owner, now.plusDays(2));
        Long freeTask = task(null, owner, now.plusDays(3));

        Map<Long, JsonNode> byId = new HashMap<>();
        getOk(admin, "/api/tasks", "assignedTo", owner.getId().toString())
            .get("content").forEach(n -> byId.put(n.get("id").asLong(), n));
        assertThat(byId.get(saleTask).get("leadPipelineCode").asText()).isEqualTo(LeadPipeline.SALES);
        assertThat(byId.get(vacancyTask).get("leadPipelineCode").asText()).isEqualTo(LeadPipeline.HR);
        assertThat(byId.get(freeTask).get("leadPipelineCode").isNull()).isTrue();
        // Bitta vazifa (GET /api/tasks/{id}) ham
        assertThat(getOk(admin, "/api/tasks/" + vacancyTask).get("leadPipelineCode").asText()).isEqualTo(LeadPipeline.HR);

        // N+1 yo'q: vazifalar (har biri boshqa lid) ko'paysa ham so'rovlar soni o'zgarmaydi
        String[] params = {"assignedTo", owner.getId().toString()};
        statements(admin, "/api/tasks", params);                       // isitish (keshlar)
        long before = statements(admin, "/api/tasks", params);
        for (int i = 0; i < 4; i++) {
            task(lead(i % 2 == 0 ? "NEW" : "VAKANSIYA", owner), owner, now.plusDays(4 + i));
        }
        long after = statements(admin, "/api/tasks", params);
        assertThat(after).as("3 → 7 vazifa: so'rovlar soni bir xil").isEqualTo(before);
    }
}
