package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadStage;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.service.LeadStageService;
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
 * V103 TASK 1 — {@code lead_stages.show_on_board}: doskadan yashirilgan bosqich kanban va kanban-stats ustunlaridan
 * chiqadi (unassigned hisobidan ham), ro'yxat / filtr / karta / voronka javobi o'zgarmaydi, tizim bosqichini ham
 * yashirish mumkin (kind/category o'zgarmaydi), lidni yashirin bosqichga o'tkazish va konvertatsiya ishlaydi.
 */
class LeadStageShowOnBoardTest extends Phase5ItBase {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired LeadRepository leadRepository;
    @Autowired LeadStageRepository stageRepository;
    @Autowired LeadStageService leadStageService;
    @Autowired ObjectMapper objectMapper;

    private User admin;
    private User head;
    private User sm;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        head = newUser(UserRole.SALES_HEAD);
        sm = newUser(UserRole.SALES_MANAGER);
    }

    @AfterEach
    void restoreBoard() {
        // bosqichlar jadvali testlar orasida tozalanmaydi — ko'rinishni asl holiga qaytaramiz
        jdbc.update("UPDATE lead_stages SET show_on_board = TRUE WHERE show_on_board = FALSE");
        leadStageService.invalidate();
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Long lead(String status, User assignee) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("Doska " + SEQ.incrementAndGet())
            .phone("+99891" + String.format("%07d", 3_000_000 + SEQ.incrementAndGet() + System.nanoTime() % 1_000_000))
            .status(status).source("WEBSITE")
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode kanban(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads/kanban-stats").with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return json(mvc.perform(req).andExpect(status().isOk())).at("/data");
    }

    private static Map<String, Long> columns(JsonNode data) {
        Map<String, Long> out = new LinkedHashMap<>();
        data.at("/columns").forEach(c -> out.put(c.get("status").asText(), c.get("count").asLong()));
        return out;
    }

    private List<Long> ids(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads").with(as(as)).param("size", "100");
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        List<Long> out = new ArrayList<>();
        json(mvc.perform(req).andExpect(status().isOk())).at("/data/content")
            .forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private LeadStage stage(String code) {
        return stageRepository.findAll().stream().filter(s -> code.equals(s.getCode())).findFirst().orElseThrow();
    }

    /** {@code PUT /api/lead-stages/{id}} — mavjud nom/rang bilan, faqat {@code showOnBoard} o'zgaradi. */
    private ResultActions setShowOnBoard(String code, boolean value) throws Exception {
        LeadStage s = stage(code);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nameUz", s.getNameUz());
        body.put("nameRu", s.getNameRu());
        body.put("nameEn", s.getNameEn());
        body.put("color", s.getColor());
        body.put("showOnBoard", value);
        return mvc.perform(put("/api/lead-stages/" + s.getId()).with(as(admin))
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    // ── testlar ─────────────────────────────────────────────────────────

    @Test
    void hiddenStage_notInKanban_butListFilterCardAndPipelinesUnchanged() throws Exception {
        Long assigned = lead("CONTACTED", sm);
        Long unassigned = lead("CONTACTED", null);
        lead("NEW", null);

        JsonNode before = kanban(head);
        assertThat(columns(before)).containsEntry("CONTACTED", 2L);
        long unassignedBefore = before.at("/unassigned/count").asLong();
        assertThat(unassignedBefore).isEqualTo(2L);

        setShowOnBoard("CONTACTED", false)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.showOnBoard").value(false))
            .andExpect(jsonPath("$.data.code").value("CONTACTED"));

        // kanban: ustun ham, uning lidlari ham (unassigned hisobida ham) yo'q — tez yo'l va filtrli yo'l
        JsonNode after = kanban(head);
        assertThat(columns(after)).doesNotContainKey("CONTACTED").containsKey("NEW");
        assertThat(after.at("/unassigned/count").asLong()).isEqualTo(1L);
        assertThat(columns(kanban(head, "source", "WEBSITE"))).doesNotContainKey("CONTACTED").containsEntry("NEW", 1L);
        assertThat(columns(kanban(sm))).doesNotContainKey("CONTACTED");
        assertThat(columns(kanban(head, "stages", "CONTACTED"))).as("bosqich filtri bilan ham doskada yo'q").isEmpty();

        // ro'yxat, bosqich filtri, karta — o'zgarmaydi
        assertThat(ids(head)).contains(assigned, unassigned);
        assertThat(ids(head, "stages", "CONTACTED")).containsExactlyInAnyOrder(assigned, unassigned);
        assertThat(ids(head, "stageId", String.valueOf(stage("CONTACTED").getId())))
            .containsExactlyInAnyOrder(assigned, unassigned);
        mvc.perform(get("/api/leads/" + assigned).with(as(sm)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("CONTACTED"));

        // bosqichlar va voronkalar javobida showOnBoard
        JsonNode stages = json(mvc.perform(get("/api/lead-stages").with(as(sm))).andExpect(status().isOk()));
        Map<String, Boolean> shown = new LinkedHashMap<>();
        stages.at("/data").forEach(s -> shown.put(s.get("code").asText(), s.get("showOnBoard").asBoolean()));
        assertThat(shown).containsEntry("CONTACTED", false).containsEntry("NEW", true);
        JsonNode pipelines = json(mvc.perform(get("/api/lead-pipelines").with(as(head))).andExpect(status().isOk()));
        List<String> hiddenInPipelines = new ArrayList<>();
        pipelines.at("/data").forEach(p -> p.get("stages").forEach(s -> {
            if (!s.get("showOnBoard").asBoolean()) {
                hiddenInPipelines.add(s.get("code").asText());
            }
        }));
        assertThat(hiddenInPipelines).containsExactly("CONTACTED");

        // qaytarish — yana doskada
        setShowOnBoard("CONTACTED", true).andExpect(status().isOk());
        assertThat(columns(kanban(head))).containsEntry("CONTACTED", 2L);
    }

    @Test
    void systemStage_canBeHidden_kindCategoryUnchanged_moveAndConvertStillWork() throws Exception {
        LeadStage converted = stage("CONVERTED_OFFLINE");
        setShowOnBoard("CONVERTED_OFFLINE", false)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.showOnBoard").value(false))
            .andExpect(jsonPath("$.data.kind").value(converted.getKind().name()))
            .andExpect(jsonPath("$.data.category").value(converted.getCategory().name()));
        setShowOnBoard("REJECTED", false).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.kind").value("REJECTED"))
            .andExpect(jsonPath("$.data.category").value("LOST"));
        assertThat(leadStageService.convertedCodes()).contains("CONVERTED_OFFLINE");
        assertThat(leadStageService.isRejected("REJECTED")).isTrue();

        // Konvertatsiya yashirin bosqichga — avvalgidek
        Long leadId = lead("OFFLINE_PAID", sm);
        mvc.perform(post("/api/leads/" + leadId + "/convert").with(as(head))
                .contentType(MediaType.APPLICATION_JSON).content("{\"studyFormat\":\"OFFLINE\"}"))
            .andExpect(status().isCreated());
        assertThat(inTx(() -> leadRepository.findById(leadId).orElseThrow().getStatus())).isEqualTo("CONVERTED_OFFLINE");

        // Oddiy bosqich ham yashirilgan: lidni unga o'tkazish (kanban drag / karta) ishlaydi
        setShowOnBoard("CONTACTED", false).andExpect(status().isOk());
        Long other = lead("NEW", sm);
        mvc.perform(patch("/api/leads/" + other + "/status").with(as(sm))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CONTACTED\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("CONTACTED"));

        Map<String, Long> cols = columns(kanban(head));
        assertThat(cols).doesNotContainKeys("CONVERTED_OFFLINE", "REJECTED", "CONTACTED").containsKey("NEW");
        assertThat(ids(head, "stages", "CONVERTED_OFFLINE")).containsExactly(leadId);
        assertThat(ids(head, "stages", "CONTACTED")).containsExactly(other);
    }

    @Test
    void createWithShowOnBoardFalse_andSalesManagerCannotEdit() throws Exception {
        String body = "{\"nameUz\":\"Doskasiz bosqich\",\"nameRu\":\"Без доски\",\"nameEn\":\"Off board\","
            + "\"color\":\"info\",\"showOnBoard\":false}";
        JsonNode created = json(mvc.perform(post("/api/lead-stages").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.showOnBoard").value(false)));
        String code = created.at("/data/code").asText();
        Long id = created.at("/data/id").asLong();
        try {
            assertThat(columns(kanban(head))).doesNotContainKey(code);
            assertThat(leadStageService.showsOnBoard(code)).isFalse();
            assertThat(leadStageService.showsOnBoard("NO_SUCH_STAGE")).as("noma'lum kod — doskada").isTrue();

            mvc.perform(put("/api/lead-stages/" + id).with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                    .content(body.replace("false", "true")))
                .andExpect(status().isForbidden());
        } finally {
            jdbc.update("DELETE FROM lead_stages WHERE id = ?", id);
            leadStageService.invalidate();
        }
    }
}
