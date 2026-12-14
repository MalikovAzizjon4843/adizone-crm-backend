package com.crm.security;

import com.crm.dashboard.DashboardQueries;
import com.crm.entity.Lead;
import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.LeadStage;
import com.crm.entity.MetaLeadForm;
import com.crm.entity.MetaLeadFormQuestion;
import com.crm.entity.User;
import com.crm.entity.enums.MetaCrmField;
import com.crm.entity.enums.MetaFormType;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.repository.MetaLeadFormQuestionRepository;
import com.crm.repository.MetaLeadFormRepository;
import com.crm.service.DashboardService;
import com.crm.service.LeadStageService;
import com.crm.service.MetaLeadIngestService;
import com.crm.service.MetaLeadPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V101 TASK 1 — voronkalar: seed (SALES default / HR), {@code GET /api/lead-pipelines} rol bo'yicha, kanban / ro'yxat /
 * filtr / hisoblagichlar {@code pipelineId} bilan, voronkalararo ko'chirish (bitta, bulk, audit), SALES_MANAGER ko'rinishi
 * ({@code visible_roles} + LeadScope), HR lidni o'quvchiga aylantirish taqiqi, sotuv analitikasi HR ni sanamasligi,
 * Meta HR formasi → HR voronkasi, rad etish sababi voronkasi.
 */
class LeadPipelineTest extends Phase5ItBase {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired LeadRepository leadRepository;
    @Autowired LeadPipelineRepository pipelineRepository;
    @Autowired LeadStageRepository stageRepository;
    @Autowired LeadStageService leadStageService;
    @Autowired LeadRejectReasonRepository reasonRepository;
    @Autowired MetaLeadIngestService ingestService;
    @Autowired MetaLeadFormRepository formRepository;
    @Autowired MetaLeadFormQuestionRepository questionRepository;
    @Autowired DashboardQueries dashboardQueries;
    @Autowired DashboardService dashboardService;
    @Autowired ObjectMapper objectMapper;

    private User admin;
    private User head;
    private User sm;
    private Long salesId;
    private Long hrId;
    private String hrRolesBefore;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        head = newUser(UserRole.SALES_HEAD);
        sm = newUser(UserRole.SALES_MANAGER);
        salesId = pipelineRepository.findByCode(LeadPipeline.SALES).orElseThrow().getId();
        LeadPipeline hr = pipelineRepository.findByCode(LeadPipeline.HR).orElseThrow();
        hrId = hr.getId();
        hrRolesBefore = hr.getVisibleRoles();
    }

    @AfterEach
    void restoreHr() {
        // voronkalar jadvali testlar orasida tozalanmaydi — HR ko'rinishini asl holiga qaytaramiz
        inTx(() -> {
            LeadPipeline hr = pipelineRepository.findById(hrId).orElseThrow();
            hr.setVisibleRoles(hrRolesBefore);
            pipelineRepository.save(hr);
        });
        leadStageService.invalidate();
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Long lead(String status, User assignee) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("Voronka " + SEQ.incrementAndGet())
            .phone("+99890" + String.format("%07d", 2_000_000 + SEQ.incrementAndGet())).status(status)
            .source("WEBSITE")
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private List<Long> ids(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads").with(as(as)).param("size", "100");
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        List<Long> out = new ArrayList<>();
        json(mvc.perform(req).andExpect(status().isOk())).at("/data/content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private Map<String, Long> kanban(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads/kanban-stats").with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        Map<String, Long> out = new LinkedHashMap<>();
        json(mvc.perform(req).andExpect(status().isOk())).at("/data/columns")
            .forEach(c -> out.put(c.get("status").asText(), c.get("count").asLong()));
        return out;
    }

    private String stageOf(Long leadId) {
        return inTx(() -> leadRepository.findById(leadId).orElseThrow().getStatus());
    }

    private ResultActions patchStatus(User as, Long leadId, String body) throws Exception {
        return mvc.perform(patch("/api/leads/" + leadId + "/status").with(as(as))
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ── seed va API ─────────────────────────────────────────────────────

    @Test
    void seed_salesDefault_hrWithStages_stageCrudByPipeline() throws Exception {
        LeadPipeline sales = pipelineRepository.findById(salesId).orElseThrow();
        LeadPipeline hr = pipelineRepository.findById(hrId).orElseThrow();
        assertThat(sales.getIsDefault()).isTrue();
        assertThat(sales.getCountsInSales()).isTrue();
        assertThat(sales.getNameUz()).isEqualTo("Sotuv");
        assertThat(hr.getIsDefault()).isFalse();
        assertThat(hr.getCountsInSales()).isFalse();
        assertThat(hr.getNameUz()).isEqualTo("Vakansiya");
        assertThat(hr.getVisibleRoles()).contains("SUPER_ADMIN", "ADMIN", "SALES_HEAD").doesNotContain("SALES_MANAGER");

        Map<String, LeadStage> byCode = new LinkedHashMap<>();
        stageRepository.findAll().forEach(s -> byCode.put(s.getCode(), s));
        assertThat(byCode.get("NEW").getPipelineId()).isEqualTo(salesId);
        assertThat(byCode.get("REJECTED").getPipelineId()).isEqualTo(salesId);
        for (String code : List.of("VAKANSIYA", "SUHBAT", "HR_HIRED", "HR_REJECTED")) {
            assertThat(byCode.get(code).getPipelineId()).as(code).isEqualTo(hrId);
        }
        assertThat(byCode.get("HR_HIRED").getCategory().name()).isEqualTo("WON");
        assertThat(byCode.get("HR_REJECTED").getCategory().name()).isEqualTo("LOST");
        assertThat(leadStageService.rejectedCode()).as("sotuv rad etish bosqichi ustun").isEqualTo("REJECTED");
        assertThat(leadStageService.isClosed("HR_HIRED")).as("HR yakuniy bosqichi yopiq").isTrue();
        assertThat(leadStageService.requiresTask("HR_HIRED")).isFalse();

        // Bosqichlar boshqaruvi voronka bo'yicha
        List<String> hrStages = new ArrayList<>();
        json(mvc.perform(get("/api/lead-stages").param("pipelineId", hrId.toString()).with(as(admin)))
            .andExpect(status().isOk())).get("data").forEach(n -> hrStages.add(n.get("code").asText()));
        assertThat(hrStages).containsExactly("VAKANSIYA", "SUHBAT", "HR_HIRED", "HR_REJECTED");

        // Yangi bosqich HR ga
        String code = "HR_TEST_" + SEQ.incrementAndGet();
        JsonNode created = json(mvc.perform(post("/api/lead-stages").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"nameUz\":\"Test\",\"nameRu\":\"Тест\",\"nameEn\":\"Test\","
                    + "\"color\":\"info\",\"kind\":\"OPEN\",\"pipelineId\":" + hrId + "}"))
            .andExpect(status().is2xxSuccessful()));
        assertThat(created.at("/data/pipelineId").asLong()).isEqualTo(hrId);
        assertThat(created.at("/data/pipelineCode").asText()).isEqualTo("HR");
        inTx(() -> stageRepository.deleteById(created.at("/data/id").asLong()));
        leadStageService.invalidate();
    }

    @Test
    void listPipelines_visibleByRole_withStagesAndCounts() throws Exception {
        lead("NEW", null);
        lead("VAKANSIYA", null);
        lead("SUHBAT", sm);

        JsonNode adminList = json(mvc.perform(get("/api/lead-pipelines").with(as(admin))).andExpect(status().isOk()));
        Map<String, JsonNode> byCode = new LinkedHashMap<>();
        adminList.get("data").forEach(p -> byCode.put(p.get("code").asText(), p));
        assertThat(byCode.keySet()).containsExactly("SALES", "HR");
        assertThat(byCode.get("SALES").get("leads").asLong()).isEqualTo(1);
        assertThat(byCode.get("HR").get("leads").asLong()).isEqualTo(2);
        assertThat(byCode.get("HR").get("countsInSales").asBoolean()).isFalse();
        List<String> hrStageCodes = new ArrayList<>();
        byCode.get("HR").get("stages").forEach(s -> hrStageCodes.add(s.get("code").asText()));
        assertThat(hrStageCodes).containsExactly("VAKANSIYA", "SUHBAT", "HR_HIRED", "HR_REJECTED");

        List<String> headCodes = new ArrayList<>();
        json(mvc.perform(get("/api/lead-pipelines").with(as(head))).andExpect(status().isOk())).get("data")
            .forEach(p -> headCodes.add(p.get("code").asText()));
        assertThat(headCodes).containsExactly("SALES", "HR");

        List<String> smCodes = new ArrayList<>();
        json(mvc.perform(get("/api/lead-pipelines").with(as(sm))).andExpect(status().isOk())).get("data")
            .forEach(p -> smCodes.add(p.get("code").asText()));
        assertThat(smCodes).as("HR sotuvchiga standart ko'rinmaydi").containsExactly("SALES");

        mvc.perform(get("/api/lead-pipelines").param("all", "true").with(as(sm)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("leadPipeline.allForbidden"));
        // Yozish — faqat SA/ADMIN
        mvc.perform(put("/api/lead-pipelines/" + hrId).with(as(head)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"nameUz\":\"X\"}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void kanbanListFilterAndCounters_byPipeline() throws Exception {
        Long sale = lead("NEW", null);
        Long vacancy = lead("VAKANSIYA", null);
        Long interview = lead("SUHBAT", null);

        assertThat(ids(admin)).as("standart — default (Sotuv) voronka").contains(sale).doesNotContain(vacancy, interview);
        assertThat(ids(admin, "pipelineId", hrId.toString())).containsExactlyInAnyOrder(vacancy, interview);
        assertThat(ids(admin, "pipelineId", "HR")).as("kod bilan ham").containsExactlyInAnyOrder(vacancy, interview);
        assertThat(ids(admin, "pipelineId", "all")).contains(sale, vacancy, interview);
        assertThat(ids(admin, "pipelineId", hrId.toString(), "stages", "SUHBAT")).containsExactly(interview);

        Map<String, Long> salesCols = kanban(admin);
        assertThat(salesCols).containsKey("NEW").doesNotContainKeys("VAKANSIYA", "SUHBAT", "HR_HIRED");
        assertThat(salesCols.get("NEW")).isEqualTo(1);
        Map<String, Long> hrCols = kanban(admin, "pipelineId", hrId.toString());
        assertThat(hrCols.keySet()).containsExactly("VAKANSIYA", "SUHBAT", "HR_HIRED", "HR_REJECTED");
        assertThat(hrCols.get("VAKANSIYA")).isEqualTo(1);
        assertThat(hrCols.get("SUHBAT")).isEqualTo(1);
        mvc.perform(get("/api/leads/kanban-stats").param("pipelineId", hrId.toString()).with(as(admin)))
            .andExpect(jsonPath("$.data.pipelineId").value(hrId));

        mvc.perform(get("/api/leads").param("pipelineId", "NOPE").with(as(admin)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadPipeline.notFound"));

        // Hisoblagichlar
        JsonNode salesStats = json(mvc.perform(get("/api/leads/stats").with(as(admin))).andExpect(status().isOk()));
        JsonNode hrStats = json(mvc.perform(get("/api/leads/stats").param("pipelineId", "HR").with(as(admin)))
            .andExpect(status().isOk()));
        assertThat(salesStats.toString()).isNotEqualTo(hrStats.toString());
        assertThat(salesStats.at("/data/total").asLong()).isEqualTo(1);
        assertThat(hrStats.at("/data/total").asLong()).isEqualTo(2);
    }

    // ── voronkalararo ko'chirish ────────────────────────────────────────

    @Test
    void move_single_and_bulk_betweenPipelines_audited() throws Exception {
        Long a = lead("NEW", null);
        Long b = lead("NEW", null);
        Long c = lead("CONTACTED", null);

        patchStatus(admin, a, "{\"status\":\"HR_HIRED\"}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("HR_HIRED"))
            .andExpect(jsonPath("$.data.pipelineId").value(hrId))
            .andExpect(jsonPath("$.data.pipelineCode").value("HR"));
        assertThat(ids(admin, "pipelineId", "HR")).contains(a);
        assertThat(ids(admin)).doesNotContain(a);

        // Audit: pipeline o'zgarishi va xulosa
        long deadline = System.currentTimeMillis() + 5_000;
        String details = null;
        while (System.currentTimeMillis() < deadline) {
            List<String> rows = jdbc.query("SELECT details_json FROM audit_logs WHERE entity_type = 'Lead' AND entity_id = ?"
                + " ORDER BY id DESC", (rs, i) -> rs.getString("details_json"), a);
            details = rows.stream().filter(d -> d != null && d.contains("pipeline")).findFirst().orElse(null);
            if (details != null) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(details).as("audit details_json").isNotNull().contains("SALES").contains("HR");

        // Bulk: HR ga rad etish (sabab majburiy) — sabab global (voronkasiz)
        LeadRejectReason global = inTx(() -> reasonRepository.save(LeadRejectReason.builder()
            .name("Global " + System.nanoTime()).requiresComment(false).sortOrder(90).isActive(true).build()));
        JsonNode bulk = json(mvc.perform(post("/api/leads/bulk-status").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":[" + b + "," + c + "],\"status\":\"HR_REJECTED\",\"rejectReasonId\":"
                    + global.getId() + "}"))
            .andExpect(status().isOk()));
        assertThat(bulk.at("/data/updated").asInt()).isEqualTo(2);
        assertThat(stageOf(b)).isEqualTo("HR_REJECTED");
        assertThat(stageOf(c)).isEqualTo("HR_REJECTED");

        // Va qaytib sotuvga (bulk)
        bulk = json(mvc.perform(post("/api/leads/bulk-status").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":[" + b + "],\"status\":\"REJECTED\",\"rejectReasonId\":" + global.getId() + "}"))
            .andExpect(status().isOk()));
        assertThat(bulk.at("/data/updated").asInt()).isEqualTo(1);
        assertThat(ids(admin)).contains(b);
    }

    @Test
    void rejectReason_ofOtherPipeline_isRejected() throws Exception {
        LeadRejectReason hrOnly = inTx(() -> reasonRepository.save(LeadRejectReason.builder()
            .name("HR sababi " + System.nanoTime()).requiresComment(false).sortOrder(91).isActive(true)
            .pipelineId(hrId).build()));
        Long sale = lead("NEW", null);
        patchStatus(admin, sale, "{\"status\":\"REJECTED\",\"rejectReasonId\":" + hrOnly.getId() + "}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.pipelineMismatch"));
        Long vacancy = lead("VAKANSIYA", null);
        patchStatus(admin, vacancy, "{\"status\":\"HR_REJECTED\",\"rejectReasonId\":" + hrOnly.getId() + "}")
            .andExpect(status().isOk());

        // Ro'yxat voronka bo'yicha: HR sababi sotuv ro'yxatida yo'q
        List<Long> salesReasons = new ArrayList<>();
        json(mvc.perform(get("/api/leads/reject-reasons").param("pipelineId", salesId.toString()).with(as(admin)))
            .andExpect(status().isOk())).get("data").forEach(n -> salesReasons.add(n.get("id").asLong()));
        assertThat(salesReasons).doesNotContain(hrOnly.getId());
        List<Long> hrReasons = new ArrayList<>();
        json(mvc.perform(get("/api/leads/reject-reasons").param("pipelineId", hrId.toString()).with(as(admin)))
            .andExpect(status().isOk())).get("data").forEach(n -> hrReasons.add(n.get("id").asLong()));
        assertThat(hrReasons).contains(hrOnly.getId());
    }

    // ── ko'rinish (SALES_MANAGER, LeadScope) ────────────────────────────

    @Test
    void salesManager_hrHiddenByDefault_visibleOwnOnlyAfterVisibleRoles() throws Exception {
        Long ownSale = lead("NEW", sm);
        Long ownVacancy = lead("VAKANSIYA", sm);
        Long otherVacancy = lead("VAKANSIYA", head);

        assertThat(ids(sm)).contains(ownSale).doesNotContain(ownVacancy);
        assertThat(ids(sm, "pipelineId", "all")).as("all — ham yashirin voronka chiqmaydi")
            .contains(ownSale).doesNotContain(ownVacancy, otherVacancy);
        mvc.perform(get("/api/leads").param("pipelineId", hrId.toString()).with(as(sm)))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("leadPipeline.notFound"));
        mvc.perform(get("/api/leads/" + ownVacancy).with(as(sm))).andExpect(status().isNotFound());
        assertThat(kanban(sm)).doesNotContainKeys("VAKANSIYA");
        patchStatus(sm, ownSale, "{\"status\":\"HR_HIRED\"}")
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("lead.pipeline.forbidden"));
        assertThat(stageOf(ownSale)).isEqualTo("NEW");

        // ADMIN HR ni sotuvchilarga ochadi — endi faqat O'Z lidlari
        mvc.perform(put("/api/lead-pipelines/" + hrId).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visibleRoles\":[\"ADMIN\",\"SALES_HEAD\",\"SALES_MANAGER\"]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.visibleRoles[?(@ == 'SALES_MANAGER')]").exists())
            .andExpect(jsonPath("$.data.visibleRoles[?(@ == 'SUPER_ADMIN')]").exists());
        assertThat(ids(sm, "pipelineId", hrId.toString())).containsExactly(ownVacancy);
        mvc.perform(get("/api/leads/" + ownVacancy).with(as(sm))).andExpect(status().isOk());
        mvc.perform(get("/api/leads/" + otherVacancy).with(as(sm))).andExpect(status().isNotFound());
        assertThat(kanban(sm, "pipelineId", hrId.toString()).get("VAKANSIYA")).isEqualTo(1);
    }

    @Test
    void hrLead_cannotBeConvertedToStudent() throws Exception {
        Long vacancy = lead("SUHBAT", null);
        mvc.perform(post("/api/leads/" + vacancy + "/convert").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"studyFormat\":\"OFFLINE\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.pipeline.convertNotAllowed"));
    }

    @Test
    void staffCreate_intoHrPipeline_firstStage_andMismatch() throws Exception {
        mvc.perform(post("/api/leads").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Nomzod\",\"phone\":\"+998901234567\",\"pipelineId\":" + hrId + "}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.status").value("VAKANSIYA"))
            .andExpect(jsonPath("$.data.pipelineCode").value("HR"));
        mvc.perform(post("/api/leads").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Nomzod\",\"phone\":\"+998901234567\",\"pipelineId\":" + hrId
                    + ",\"status\":\"NEW\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.pipeline.stageMismatch"));
        mvc.perform(post("/api/leads").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Nomzod\",\"phone\":\"+998901234567\",\"status\":\"VAKANSIYA\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("lead.pipeline.forbidden"));
    }

    // ── hisobotlar HR ni sanamaydi ──────────────────────────────────────

    @Test
    void salesAnalytics_excludeHrPipeline_optionalPipelineFilter() throws Exception {
        Long sale = lead("NEW", sm);
        Long vacancy = lead("VAKANSIYA", sm);
        String today = LocalDate.now().toString();

        JsonNode sources = json(mvc.perform(get("/api/analytics/sources").param("from", today).param("to", today)
            .with(as(admin))).andExpect(status().isOk()));
        assertThat(sources.at("/data/total/leads").asLong()).as("faqat sotuv voronkasi").isEqualTo(1);
        JsonNode hrSources = json(mvc.perform(get("/api/analytics/sources").param("from", today).param("to", today)
            .param("pipelineId", "HR").with(as(admin))).andExpect(status().isOk()));
        assertThat(hrSources.at("/data/total/leads").asLong()).isEqualTo(1);

        LocalDateTime a = LocalDate.now().atStartOfDay();
        LocalDateTime b = a.plusDays(1);
        assertThat(inTx(() -> dashboardQueries.leadsCreated(a, b).stream().map(Lead::getId).toList()))
            .containsExactly(sale);
        assertThat(inTx(() -> dashboardQueries.leadsTouched(a, b).stream().map(Lead::getId).toList()))
            .containsExactly(sale);
        assertThat(inTx(() -> dashboardQueries.leadsCreated(a, b, hrId).stream().map(Lead::getId).toList()))
            .containsExactly(vacancy);

        // Eski dashboard: "yangi buyurtmalar" HR siz
        assertThat(inTx(() -> dashboardService.getStats().getNewOrders())).isEqualTo(1L);
    }

    // ── Meta forma → voronka ────────────────────────────────────────────

    private MetaLeadForm form(MetaFormType type, Long pipelineId) {
        String formId = String.valueOf(9_000_000_000L + SEQ.incrementAndGet() * 7 + System.nanoTime() % 1000);
        return inTx(() -> {
            MetaLeadForm f = formRepository.save(MetaLeadForm.builder().formId(formId)
                .name("MA | vakansiya operator " + formId).leadType(type).pipelineId(pipelineId).build());
            questionRepository.save(MetaLeadFormQuestion.builder().form(f).questionKey("full_name").label("Ism")
                .crmField(MetaCrmField.FULL_NAME).sortOrder(0).build());
            questionRepository.save(MetaLeadFormQuestion.builder().form(f).questionKey("phone_number").label("Telefon")
                .crmField(MetaCrmField.PHONE).sortOrder(1).build());
            return f;
        });
    }

    private MetaLeadIngestService.IngestResult ingest(MetaLeadForm f, String phone) {
        return inTx(() -> ingestService.ingest(new MetaLeadPayload("lg-" + System.nanoTime(), f.getFormId(), null, "fb",
            null, List.of(new MetaLeadPayload.FieldValue("full_name", List.of("Nomzod")),
                new MetaLeadPayload.FieldValue("phone_number", List.of(phone))), "{}"), false));
    }

    @Test
    void metaHrForm_createsLeadInHrFirstStage_duplicateOnlyWithinPipeline() throws Exception {
        String phone = "+998935550011";
        Long sale = lead("NEW", null);
        inTx(() -> {
            Lead l = leadRepository.findById(sale).orElseThrow();
            l.setPhone(phone);
            leadRepository.save(l);
        });

        MetaLeadForm hrForm = form(MetaFormType.HR, null);
        var first = ingest(hrForm, phone);
        assertThat(first.created()).as("sotuvdagi ochiq lid HR arizasini yutmaydi").isTrue();
        assertThat(stageOf(first.leadId())).isEqualTo("VAKANSIYA");
        var second = ingest(hrForm, phone);
        assertThat(second.created()).as("HR ichida — dublikat").isFalse();
        assertThat(second.leadId()).isEqualTo(first.leadId());

        MetaLeadForm studentInHr = form(MetaFormType.STUDENT, hrId);
        var viaPipeline = ingest(studentInHr, "+998935550022");
        assertThat(viaPipeline.created()).isTrue();
        assertThat(stageOf(viaPipeline.leadId())).isEqualTo("VAKANSIYA");

        MetaLeadForm plain = form(MetaFormType.STUDENT, null);
        var salesLead = ingest(plain, "+998935550033");
        assertThat(stageOf(salesLead.leadId())).isEqualTo("NEW");

        // Forma sozlamasi: voronka va unga mos bosqich
        mvc.perform(put("/api/meta/forms/" + plain.getFormId()).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pipelineId\":" + hrId + ",\"defaultStageCode\":\"NEW\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("meta.form.stagePipelineMismatch"));
        mvc.perform(put("/api/meta/forms/" + plain.getFormId()).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pipelineId\":" + hrId + ",\"defaultStageCode\":\"SUHBAT\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.form.pipelineId").value(hrId))
            .andExpect(jsonPath("$.data.form.pipelineCode").value("HR"))
            .andExpect(jsonPath("$.data.form.pipelineDefault").value(false));
        assertThat(stageOf(ingest(plain, "+998935550044").leadId())).isEqualTo("SUHBAT");
        mvc.perform(put("/api/meta/forms/" + plain.getFormId()).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clearPipeline\":true,\"defaultStageCode\":\"\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.form.pipelineId").value(salesId))
            .andExpect(jsonPath("$.data.form.pipelineDefault").value(true));
    }
}
