package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadComment;
import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.UserRole;
import com.crm.notification.DispatchResult;
import com.crm.notification.NotificationEvent;
import com.crm.notification.NotificationRequest;
import com.crm.notification.NotificationService;
import com.crm.notification.NotificationType;
import com.crm.repository.LeadCommentRepository;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.repository.TaskRepository;
import com.crm.service.LeadStageService;
import com.crm.service.TargetologPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V103 TASK 2 — TARGETOLOG (faqat o'qish): ruxsat etilgan GET lar (lidlar, karta, voronkalar, bosqichlar, sabablar,
 * Meta/UTM, analitika), har o'zgartiruvchi endpoint turida 403, eksport va taqiqlangan bo'limlar 403, LeadScope —
 * barcha sotuv lidlari (mas'ulidan qat'i nazar) va HR ko'rinmaydi, revenue null, telefon sozlamasi, mas'ul
 * ro'yxatida yo'q va mas'ul qilib bo'lmaydi, bildirishnoma olmaydi, haqiqiy JWT bilan login va 403.
 */
class TargetologAccessTest extends Phase5ItBase {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired LeadRepository leadRepository;
    @Autowired LeadStageRepository stageRepository;
    @Autowired LeadPipelineRepository pipelineRepository;
    @Autowired LeadRejectReasonRepository reasonRepository;
    @Autowired LeadCommentRepository commentRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired LeadStageService leadStageService;
    @Autowired NotificationService notificationService;
    @Autowired TargetologPolicy targetologPolicy;
    @Autowired ObjectMapper objectMapper;

    private User targ;
    private User sm;
    private User head;
    private User admin;
    private User superAdmin;
    private Long hrId;

    @BeforeEach
    void setUp() {
        targ = newUser(UserRole.TARGETOLOG);
        sm = newUser(UserRole.SALES_MANAGER);
        head = newUser(UserRole.SALES_HEAD);
        admin = newUser(UserRole.ADMIN);
        superAdmin = newUser(UserRole.SUPER_ADMIN);
        hrId = pipelineRepository.findByCode(LeadPipeline.HR).orElseThrow().getId();
        leadStageService.invalidate();
    }

    @AfterEach
    void restorePolicy() {
        ReflectionTestUtils.setField(targetologPolicy, "showPhone", true);
        ReflectionTestUtils.setField(targetologPolicy, "showRevenue", false);
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Long lead(String status, User assignee) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("Targetolog " + SEQ.incrementAndGet())
            .phone("+99894" + String.format("%07d", 4_000_000 + SEQ.incrementAndGet() + System.nanoTime() % 1_000_000))
            .status(status).source("WEBSITE").utmSource("instagram").utmCampaign("dekabr")
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode okGet(User as, String url, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get(url).with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return json(mvc.perform(req).andExpect(status().isOk())).at("/data");
    }

    private List<Long> listIds(User as, String... params) throws Exception {
        List<String> p = new ArrayList<>(List.of("size", "100"));
        p.addAll(List.of(params));
        List<Long> out = new ArrayList<>();
        okGet(as, "/api/leads", p.toArray(String[]::new)).at("/content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private ResultActions send(HttpMethod method, String url, User as) throws Exception {
        return mvc.perform(request(method, url).with(as(as))
            .contentType(MediaType.APPLICATION_JSON).content("{}"));
    }

    // ── ruxsat etilgan GET lar ─────────────────────────────────────────

    @Test
    void allowedReads_ok_andScopeIsAllSalesLeadsRegardlessOfAssignee() throws Exception {
        Long ofSm = lead("CONTACTED", sm);
        Long ofHead = lead("NEW", head);
        Long unassigned = lead("NEW", null);
        inTx(() -> {
            Lead l = leadRepository.findById(ofSm).orElseThrow();
            commentRepository.save(LeadComment.builder().lead(l).text("Izoh").statusAtComment("CONTACTED")
                .author(userRepository.findById(sm.getId()).orElseThrow()).build());
            taskRepository.save(Task.builder().title("Qo'ng'iroq").dueAt(LocalDateTime.now().plusDays(1))
                .status(TaskStatus.OPEN).assignedTo(userRepository.findById(sm.getId()).orElseThrow())
                .lead(l).autoCreated(false).build());
        });

        assertThat(listIds(targ)).contains(ofSm, ofHead, unassigned);
        assertThat(listIds(targ, "assignees", String.valueOf(sm.getId()))).containsExactly(ofSm);

        okGet(targ, "/api/leads/" + ofSm);
        assertThat(okGet(targ, "/api/leads/" + ofSm + "/comments").at("/content")).hasSize(1);
        assertThat(okGet(targ, "/api/leads/" + ofSm + "/tasks")).hasSize(1);
        okGet(targ, "/api/leads/" + ofSm + "/notes");
        okGet(targ, "/api/leads/" + ofSm + "/history");
        okGet(targ, "/api/leads/" + ofSm + "/timeline");
        okGet(targ, "/api/leads/" + ofSm + "/timeline", "page", "0", "size", "20");
        assertThat(okGet(targ, "/api/leads/kanban-stats").at("/columns")).isNotEmpty();
        okGet(targ, "/api/leads/ad-options");
        assertThat(okGet(targ, "/api/leads/utm-options").at("/sources").toString()).contains("instagram");
        okGet(targ, "/api/leads/operators");
        assertThat(okGet(targ, "/api/leads/reject-reasons")).isNotEmpty();
        assertThat(okGet(targ, "/api/lead-pipelines")).isNotEmpty();
        assertThat(okGet(targ, "/api/lead-stages")).isNotEmpty();
        okGet(targ, "/api/utm-links");
        okGet(targ, "/api/analytics/overview");
        okGet(targ, "/api/analytics/sources");
        okGet(targ, "/api/analytics/leads-by-ad");
        okGet(targ, "/api/analytics/leads-by-utm");
        assertThat(okGet(targ, "/api/auth/me").at("/role").asText()).isEqualTo("TARGETOLOG");
        okGet(targ, "/api/enums/lead-sources");
        okGet(targ, "/api/users/me");
        okGet(targ, "/api/notifications/me/unread-count");
    }

    // ── o'zgartiruvchi so'rovlar — 403 ──────────────────────────────────

    @Test
    void everyMutatingEndpointType_forbidden_andLeadUnchanged() throws Exception {
        Long leadId = lead("NEW", sm);
        Long noteLikeId = 1L;
        Long stageId = stageRepository.findAll().get(0).getId();
        Long taskId = inTx(() -> taskRepository.save(Task.builder().title("Vazifa").dueAt(LocalDateTime.now().plusDays(1))
            .status(TaskStatus.OPEN).assignedTo(userRepository.findById(sm.getId()).orElseThrow())
            .lead(leadRepository.findById(leadId).orElseThrow()).autoCreated(false).build()).getId());

        List<Object[]> calls = List.of(
            // lid
            new Object[] {HttpMethod.POST, "/api/leads"},
            new Object[] {HttpMethod.PATCH, "/api/leads/" + leadId + "/status"},
            new Object[] {HttpMethod.PATCH, "/api/leads/" + leadId + "/amount"},
            new Object[] {HttpMethod.POST, "/api/leads/" + leadId + "/convert"},
            new Object[] {HttpMethod.DELETE, "/api/leads/" + leadId},
            // mas'ul va bulk
            new Object[] {HttpMethod.PATCH, "/api/leads/" + leadId + "/assign"},
            new Object[] {HttpMethod.POST, "/api/leads/bulk-assign"},
            new Object[] {HttpMethod.POST, "/api/leads/bulk-status"},
            new Object[] {HttpMethod.POST, "/api/leads/bulk-delete"},
            // izoh / eslatma
            new Object[] {HttpMethod.POST, "/api/leads/" + leadId + "/comments"},
            new Object[] {HttpMethod.POST, "/api/leads/" + leadId + "/notes"},
            new Object[] {HttpMethod.PUT, "/api/leads/notes/" + noteLikeId},
            new Object[] {HttpMethod.DELETE, "/api/leads/notes/" + noteLikeId},
            // vazifa
            new Object[] {HttpMethod.POST, "/api/tasks"},
            new Object[] {HttpMethod.PATCH, "/api/tasks/" + taskId},
            new Object[] {HttpMethod.PATCH, "/api/tasks/" + taskId + "/complete"},
            new Object[] {HttpMethod.PATCH, "/api/tasks/" + taskId + "/reassign"},
            new Object[] {HttpMethod.PATCH, "/api/tasks/" + taskId + "/postpone"},
            new Object[] {HttpMethod.PATCH, "/api/tasks/" + taskId + "/cancel"},
            new Object[] {HttpMethod.DELETE, "/api/tasks/" + taskId},
            // bosqich / voronka / sabab / UTM havola
            new Object[] {HttpMethod.POST, "/api/lead-stages"},
            new Object[] {HttpMethod.PUT, "/api/lead-stages/" + stageId},
            new Object[] {HttpMethod.DELETE, "/api/lead-stages/" + stageId},
            new Object[] {HttpMethod.PATCH, "/api/lead-stages/reorder"},
            new Object[] {HttpMethod.POST, "/api/lead-pipelines"},
            new Object[] {HttpMethod.PUT, "/api/lead-pipelines/" + hrId},
            new Object[] {HttpMethod.POST, "/api/leads/reject-reasons"},
            new Object[] {HttpMethod.PATCH, "/api/leads/reject-reasons/1"},
            new Object[] {HttpMethod.POST, "/api/utm-links"},
            new Object[] {HttpMethod.PATCH, "/api/utm-links/1"},
            // import
            new Object[] {HttpMethod.POST, "/api/leads/import/preview"},
            new Object[] {HttpMethod.POST, "/api/leads/import/execute"},
            new Object[] {HttpMethod.POST, "/api/import/students"},
            // ochiq formaga o'xshash, lekin TARGETOLOG nomidan — ham 403 (rad etish standart)
            new Object[] {HttpMethod.POST, "/api/notifications/read-all"});
        for (Object[] c : calls) {
            send((HttpMethod) c[0], (String) c[1], targ)
                .andExpect(result -> assertThat(result.getResponse().getStatus())
                    .as(c[0] + " " + c[1]).isEqualTo(403));
        }

        Lead after = inTx(() -> leadRepository.findById(leadId).orElseThrow());
        assertThat(after.getStatus()).isEqualTo("NEW");
        assertThat(after.getAssignedUser().getId()).isEqualTo(sm.getId());
        assertThat(inTx(() -> taskRepository.findById(taskId).orElseThrow().getStatus())).isEqualTo(TaskStatus.OPEN);
    }

    // ── eksport va taqiqlangan bo'limlar ────────────────────────────────

    @Test
    void exportAndForbiddenAreas_403() throws Exception {
        Long leadId = lead("NEW", sm);
        for (String url : List.of(
                "/api/leads/export", "/api/leads/export?format=csv", "/api/leads/stats", "/api/leads/stats/without-task",
                "/api/calls", "/api/calls/recordings/stream", "/api/leads/" + leadId + "/calls", "/api/students", "/api/students/1/calls",
                "/api/payments", "/api/cash-registers", "/api/payroll", "/api/finance/report", "/api/settings/center",
                "/api/settings/leads", "/api/audit", "/api/audit-logs/entity/Lead/" + leadId, "/api/chat/conversations",
                "/api/search?q=test", "/api/tasks", "/api/tasks/my", "/api/dashboard/director",
                "/api/analytics/student-flow", "/api/analytics/students-by-source", "/api/analytics/staff",
                "/api/analytics/revenue", "/api/users", "/api/meta/forms", "/api/notices", "/api/groups",
                "/api/leads/import/abc")) {
            mvc.perform(get(url).with(as(targ)))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).as(url).isEqualTo(403));
        }
        // boshqa rollarga ta'sir yo'q
        mvc.perform(get("/api/leads/export").with(as(head))).andExpect(status().isOk());
        mvc.perform(get("/api/leads/stats").with(as(head))).andExpect(status().isOk());
    }

    // ── HR (Vakansiya) ko'rinmaydi ──────────────────────────────────────

    @Test
    void hrPipeline_invisible_everywhere() throws Exception {
        Long sales = lead("NEW", sm);
        Long hr = lead("VAKANSIYA", null);

        assertThat(listIds(targ)).contains(sales).doesNotContain(hr);
        assertThat(listIds(targ, "pipelineId", "all")).contains(sales).doesNotContain(hr);
        mvc.perform(get("/api/leads/" + hr).with(as(targ))).andExpect(status().isNotFound());
        mvc.perform(get("/api/leads/" + hr + "/timeline").with(as(targ))).andExpect(status().isNotFound());
        mvc.perform(get("/api/leads").with(as(targ)).param("pipelineId", "HR")).andExpect(status().isNotFound());
        mvc.perform(get("/api/leads/kanban-stats").with(as(targ)).param("pipelineId", String.valueOf(hrId)))
            .andExpect(status().isNotFound());
        for (String url : List.of("/api/analytics/sources", "/api/analytics/leads-by-ad", "/api/analytics/leads-by-utm",
                "/api/leads/utm-options")) {
            mvc.perform(get(url).with(as(targ)).param("pipelineId", "HR"))
                .andExpect(result -> assertThat(result.getResponse().getStatus()).as(url).isEqualTo(404));
        }

        List<String> pipelines = new ArrayList<>();
        okGet(targ, "/api/lead-pipelines").forEach(p -> pipelines.add(p.get("code").asText()));
        assertThat(pipelines).contains(LeadPipeline.SALES).doesNotContain(LeadPipeline.HR);

        List<String> stages = new ArrayList<>();
        okGet(targ, "/api/lead-stages").forEach(s -> stages.add(s.get("code").asText()));
        assertThat(stages).contains("NEW", "REJECTED").doesNotContain("VAKANSIYA", "SUHBAT", "HR_HIRED", "HR_REJECTED");
        mvc.perform(get("/api/lead-stages").with(as(targ)).param("pipelineId", String.valueOf(hrId)))
            .andExpect(status().isNotFound());

        List<Long> hrReasons = reasonRepository.findAll().stream()
            .filter(r -> hrId.equals(r.getPipelineId())).map(LeadRejectReason::getId).toList();
        assertThat(hrReasons).as("seed HR sabablari").isNotEmpty();
        List<Long> reasons = new ArrayList<>();
        okGet(targ, "/api/leads/reject-reasons").forEach(r -> reasons.add(r.get("id").asLong()));
        assertThat(reasons).isNotEmpty().doesNotContainAnyElementsOf(hrReasons);
        mvc.perform(get("/api/leads/reject-reasons").with(as(targ)).param("pipelineId", String.valueOf(hrId)))
            .andExpect(status().isNotFound());

        List<String> columns = new ArrayList<>();
        okGet(targ, "/api/leads/kanban-stats", "pipelineId", "all").at("/columns")
            .forEach(c -> columns.add(c.get("status").asText()));
        assertThat(columns).contains("NEW").doesNotContain("VAKANSIYA", "HR_HIRED");

        // boshqa rollar: HR avvalgidek (SALES_HEAD ko'radi)
        mvc.perform(get("/api/leads/" + hr).with(as(head))).andExpect(status().isOk());
        List<String> headStages = new ArrayList<>();
        okGet(head, "/api/lead-stages").forEach(s -> headStages.add(s.get("code").asText()));
        assertThat(headStages).contains("VAKANSIYA");
    }

    // ── analitika: revenue null, umumiy — faqat lidlar ──────────────────

    @Test
    void analytics_revenueNull_forTargetolog_onlyLeadsInOverview() throws Exception {
        lead("NEW", sm);
        String from = LocalDate.now().withDayOfMonth(1).toString();
        String to = LocalDate.now().toString();

        JsonNode sources = okGet(targ, "/api/analytics/sources", "from", from, "to", to);
        assertThat(sources.at("/total/revenue").isNull()).isTrue();
        sources.at("/rows").forEach(r -> assertThat(r.get("revenue").isNull()).isTrue());
        assertThat(sources.at("/total/leads").asLong()).isPositive();
        assertThat(okGet(targ, "/api/analytics/leads-by-ad", "from", from, "to", to).at("/total/revenue").isNull())
            .isTrue();
        JsonNode utm = okGet(targ, "/api/analytics/leads-by-utm", "from", from, "to", to);
        assertThat(utm.at("/total/revenue").isNull()).isTrue();
        utm.at("/rows").forEach(r -> assertThat(r.get("revenue").isNull()).isTrue());

        // boshqa rollar — tushum bor
        assertThat(okGet(admin, "/api/analytics/sources", "from", from, "to", to).at("/total/revenue").isNull())
            .isFalse();
        assertThat(okGet(head, "/api/analytics/leads-by-utm", "from", from, "to", to).at("/total/revenue").isNull())
            .isFalse();

        // sozlama: show-revenue=true — TARGETOLOG ham ko'radi
        ReflectionTestUtils.setField(targetologPolicy, "showRevenue", true);
        assertThat(okGet(targ, "/api/analytics/sources", "from", from, "to", to).at("/total/revenue").isNull())
            .isFalse();

        JsonNode overview = okGet(targ, "/api/analytics/overview", "from", from, "to", to);
        assertThat(overview.get("finance").isNull()).isTrue();
        assertThat(overview.get("students").isNull()).isTrue();
        assertThat(overview.get("groups").isNull()).isTrue();
        assertThat(overview.at("/leads/created/value").isNumber()).isTrue();
        assertThat(okGet(admin, "/api/analytics/overview", "from", from, "to", to).get("students").isNull()).isFalse();
    }

    // ── telefon sozlamasi ──────────────────────────────────────────────

    @Test
    void phone_visibleByDefault_hiddenWhenSettingOff() throws Exception {
        Long leadId = lead("NEW", sm);
        String phone = inTx(() -> leadRepository.findById(leadId).orElseThrow().getPhone());
        assertThat(okGet(targ, "/api/leads/" + leadId).at("/phone").asText()).isEqualTo(phone);

        ReflectionTestUtils.setField(targetologPolicy, "showPhone", false);
        assertThat(okGet(targ, "/api/leads/" + leadId).at("/phone").isNull()).isTrue();
        okGet(targ, "/api/leads").at("/content").forEach(n -> assertThat(n.get("phone").isNull()).isTrue());
        JsonNode feed = okGet(targ, "/api/leads/" + leadId + "/timeline");
        feed.at("/items").forEach(e -> {
            if ("CREATED".equals(e.get("type").asText())) {
                assertThat(e.at("/payload/phone").isNull() || e.at("/payload/phone").isMissingNode()).isTrue();
            }
            assertThat(e.get("type").asText()).isNotEqualTo("CALL");
        });
        // boshqa rollarga ta'sir yo'q
        assertThat(okGet(sm, "/api/leads/" + leadId).at("/phone").asText()).isEqualTo(phone);
    }

    // ── mas'ul va bildirishnomalar ──────────────────────────────────────

    @Test
    void notAnOperator_cannotBeAssigned_noNotifications() throws Exception {
        List<Long> operators = new ArrayList<>();
        okGet(head, "/api/leads/operators").forEach(o -> operators.add(o.get("id").asLong()));
        assertThat(operators).contains(sm.getId()).doesNotContain(targ.getId());
        List<Long> fromTarg = new ArrayList<>();
        okGet(targ, "/api/leads/operators").forEach(o -> fromTarg.add(o.get("id").asLong()));
        assertThat(fromTarg).doesNotContain(targ.getId());

        Long leadId = lead("NEW", sm);
        mvc.perform(request(HttpMethod.PATCH, "/api/leads/" + leadId + "/assign").with(as(superAdmin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":" + targ.getId() + "}"))
            .andExpect(status().isBadRequest());
        assertThat(inTx(() -> leadRepository.findById(leadId).orElseThrow().getAssignedUser().getId()))
            .isEqualTo(sm.getId());

        // qo'ng'iroqcha: aniq id bo'yicha ham, rol bo'yicha ham — TARGETOLOG ga yozilmaydi
        List<NotificationService.Delivered> delivered = notificationService.store(new NotificationEvent(
            NotificationType.NOTICE_NEW, Set.of(targ.getId(), head.getId()), Set.of(UserRole.TARGETOLOG), null,
            "Sarlavha", "Matn", null, null, null, false));
        assertThat(delivered).extracting(NotificationService.Delivered::username)
            .contains(head.getUsername()).doesNotContain(targ.getUsername());
        DispatchResult result = inTx(() -> notificationService.dispatch(NotificationRequest.builder()
            .type(NotificationType.NOTICE_NEW).staffRole(UserRole.TARGETOLOG).staffUserId(targ.getId())
            .arg("Sarlavha").arg("Matn").dedupeKey("v103-targ-" + SEQ.incrementAndGet()).build()));
        assertThat(result.bell()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_notifications WHERE user_id = ?", Long.class,
            targ.getId())).isZero();
    }

    // ── haqiqiy JWT: login, o'qish, yozish 403 ─────────────────────────

    @Test
    void realJwt_loginWorks_readsOk_writesForbidden_rolesListHasTargetolog() throws Exception {
        Long leadId = lead("NEW", sm);
        JsonNode login = json(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + targ.getUsername() + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isOk()));
        String bearer = "Bearer " + login.at("/data/accessToken").asText();

        mvc.perform(get("/api/leads/" + leadId).header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/leads").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(request(HttpMethod.PATCH, "/api/leads/" + leadId + "/status").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CONTACTED\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/leads/export").header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/students").header("Authorization", bearer)).andExpect(status().isForbidden());

        JsonNode roles = okGet(admin, "/api/roles");
        List<String> values = new ArrayList<>();
        roles.forEach(r -> {
            values.add(r.get("value").asText());
            if ("TARGETOLOG".equals(r.get("value").asText())) {
                assertThat(r.get("label").asText()).isEqualTo("Targetolog");
            }
        });
        assertThat(values).contains("TARGETOLOG");

        // Foydalanuvchilar sahifasidan yaratiladi (ADMIN)
        mvc.perform(post("/api/users").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"targ-new-" + SEQ.incrementAndGet() + System.nanoTime() % 100_000
                    + "\",\"password\":\"Parol12345\",\"firstName\":\"Reklama\",\"lastName\":\"Mutaxassis\","
                    + "\"role\":\"TARGETOLOG\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.role").value("TARGETOLOG"));
    }
}
