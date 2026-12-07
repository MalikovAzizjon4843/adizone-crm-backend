package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V95 TASK 2: rad etish sabablari — CRUD ruxsatlari, REJECTED ga o'tishda sabab majburiyligi (karta / kanban drag —
 * {@code PATCH /status}, kanban tez qo'shish — {@code POST /api/leads}, ommaviy — {@code POST /bulk-status}),
 * {@code requiresComment}, nofaol sabab, tarix va lenta. TASK 1: bosqich toifalari API'da.
 */
class LeadRejectReasonTest extends Phase5ItBase {

    @Autowired LeadRepository leadRepository;
    @Autowired LeadRejectReasonRepository reasonRepository;
    @Autowired ObjectMapper objectMapper;

    private User admin;
    private User sm;
    private LeadRejectReason plain;
    private LeadRejectReason needsComment;
    private LeadRejectReason inactive;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        sm = newUser(UserRole.SALES_MANAGER);
        plain = reason("Oddiy " + System.nanoTime(), false, true);
        needsComment = reason("Izohli " + System.nanoTime(), true, true);
        inactive = reason("Nofaol " + System.nanoTime(), false, false);
    }

    private LeadRejectReason reason(String name, boolean requiresComment, boolean active) {
        return inTx(() -> reasonRepository.save(LeadRejectReason.builder().name(name)
            .requiresComment(requiresComment).sortOrder(90).isActive(active).build()));
    }

    private Long lead(String status, User assignee) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("Rad " + System.nanoTime())
            .phone("+998901112233").status(status)
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private ResultActions patchStatus(User as, Long leadId, Map<String, Object> body) throws Exception {
        return mvc.perform(patch("/api/leads/" + leadId + "/status").with(as(as))
            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private Lead reload(Long id) {
        return inTx(() -> {
            Lead l = leadRepository.findById(id).orElseThrow();
            if (l.getRejectReason() != null) {
                l.getRejectReason().getName();               // proksi tranzaksiya ichida yuklansin
            }
            return l;
        });
    }

    // ── CRUD va ruxsatlar ───────────────────────────────────────────────

    @Test
    void crud_permissions_activeOnly_allForAdmins_noDelete() throws Exception {
        // Sotuvchi: faqat faollar; seed sabablari ham bor
        JsonNode list = json(mvc.perform(get("/api/leads/reject-reasons").with(as(sm))).andExpect(status().isOk()));
        List<Long> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        list.get("data").forEach(n -> {
            ids.add(n.get("id").asLong());
            names.add(n.get("name").asText());
        });
        assertThat(ids).contains(plain.getId(), needsComment.getId()).doesNotContain(inactive.getId());
        assertThat(names).contains("O'qishga kirgan", "Lokatsiya to'g'ri kelmadi", "Sifatsiz lid (Не квал)");

        // ?all=true — sotuvchiga 403, adminga nofaollari bilan
        mvc.perform(get("/api/leads/reject-reasons").param("all", "true").with(as(sm)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("leadRejectReason.allForbidden"));
        list = json(mvc.perform(get("/api/leads/reject-reasons").param("all", "true").with(as(admin)))
            .andExpect(status().isOk()));
        List<Long> all = new ArrayList<>();
        list.get("data").forEach(n -> all.add(n.get("id").asLong()));
        assertThat(all).contains(inactive.getId());

        // Yozish — faqat SA/ADMIN
        String name = "Narx qimmat " + System.nanoTime();
        mvc.perform(post("/api/leads/reject-reasons").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}"))
            .andExpect(status().isForbidden());
        JsonNode created = json(mvc.perform(post("/api/leads/reject-reasons").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"  " + name + " \",\"requiresComment\":true}"))
            .andExpect(status().isCreated()));
        long id = created.at("/data/id").asLong();
        assertThat(created.at("/data/name").asText()).isEqualTo(name);
        assertThat(created.at("/data/requiresComment").asBoolean()).isTrue();
        assertThat(created.at("/data/isActive").asBoolean()).isTrue();

        // Dublikat (registrsiz) va bo'sh nom — 400
        mvc.perform(post("/api/leads/reject-reasons").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name.toUpperCase() + "\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.duplicate"));
        mvc.perform(post("/api/leads/reject-reasons").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"  \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.name.required"));

        // PATCH — qisman: nofaol qilish, tartib
        mvc.perform(patch("/api/leads/reject-reasons/" + id).with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"isActive\":false}"))
            .andExpect(status().isForbidden());
        mvc.perform(patch("/api/leads/reject-reasons/" + id).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"isActive\":false,\"sortOrder\":7}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.isActive").value(false))
            .andExpect(jsonPath("$.data.sortOrder").value(7))
            .andExpect(jsonPath("$.data.name").value(name))
            .andExpect(jsonPath("$.data.requiresComment").value(true));

        // Haqiqiy DELETE yo'q — SUPER_ADMIN ga ham
        int deleteStatus = mvc.perform(delete("/api/leads/reject-reasons/" + id).with(as(newUser(UserRole.SUPER_ADMIN))))
            .andReturn().getResponse().getStatus();
        assertThat(deleteStatus).isBetween(400, 499);
        assertThat(reasonRepository.findById(id)).isPresent();
    }

    // ── Karta / kanban drag: PATCH /status ──────────────────────────────

    @Test
    void card_rejectRequiresReason_comment_inactive_history_feed_andClearOnLeave() throws Exception {
        Long id = lead("CONTACTED", sm);

        patchStatus(sm, id, Map.of("status", "REJECTED"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectReason.required"));
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", inactive.getId()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.inactive"));
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", 987654321L))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.notFound"));
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", needsComment.getId(), "rejectComment", "  "))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectComment.required"));
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", needsComment.getId(),
                "rejectComment", "x".repeat(2001)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectComment.tooLong"));
        assertThat(reload(id).getStatus()).as("xatolarda lid tegilmaydi").isEqualTo("CONTACTED");

        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", needsComment.getId(),
                "rejectComment", " Yunusobodda emas "))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("REJECTED"))
            .andExpect(jsonPath("$.data.stageCategory").value("LOST"))
            .andExpect(jsonPath("$.data.rejectReasonId").value(needsComment.getId()))
            .andExpect(jsonPath("$.data.rejectReasonName").value(needsComment.getName()))
            .andExpect(jsonPath("$.data.rejectComment").value("Yunusobodda emas"))
            .andExpect(jsonPath("$.data.rejectedAt").isNotEmpty());

        // REJECTED da turgan lidni qayta saqlash — sabab talab qilinmaydi (kirish emas); berilsa tuzatiladi
        patchStatus(sm, id, Map.of("status", "REJECTED")).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rejectReasonId").value(needsComment.getId()));
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", plain.getId())).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rejectReasonId").value(plain.getId()));

        // REJECTED dan chiqarish: lidda sabab tozalanadi, tarix va lentada qoladi
        patchStatus(sm, id, Map.of("status", "CONTACTED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stageCategory").value("ACTIVE"))
            .andExpect(jsonPath("$.data.rejectReasonId").doesNotExist());
        Lead after = reload(id);
        assertThat(after.getRejectReason()).isNull();
        assertThat(after.getRejectComment()).isNull();

        JsonNode history = json(mvc.perform(get("/api/leads/" + id + "/history").with(as(sm))).andExpect(status().isOk()))
            .get("data");
        JsonNode toRejected = null;
        for (JsonNode h : history) {
            if ("REJECTED".equals(h.get("toStatus").asText())) {
                toRejected = h;
            }
        }
        assertThat(toRejected).isNotNull();
        assertThat(toRejected.get("rejectReasonId").asLong()).isEqualTo(needsComment.getId());
        assertThat(toRejected.get("rejectReasonName").asText()).isEqualTo(needsComment.getName());
        assertThat(toRejected.get("rejectComment").asText()).isEqualTo("Yunusobodda emas");
        // Test soati muzlatilgan (changedAt bir xil) — tartibga emas, o'tishning o'ziga qaraymiz
        JsonNode leftRejected = null;
        for (JsonNode h : history) {
            if ("REJECTED".equals(h.path("fromStatus").asText()) && "CONTACTED".equals(h.get("toStatus").asText())) {
                leftRejected = h;
            }
        }
        assertThat(leftRejected).isNotNull();
        assertThat(leftRejected.get("rejectReasonId").isNull()).isTrue();

        JsonNode feed = json(mvc.perform(get("/api/leads/" + id + "/timeline").with(as(sm))).andExpect(status().isOk()))
            .at("/data/items");
        JsonNode stageEvent = null;
        for (JsonNode e : feed) {
            if ("STAGE_CHANGED".equals(e.get("type").asText()) && "REJECTED".equals(e.at("/payload/to").asText())) {
                stageEvent = e;
            }
        }
        assertThat(stageEvent).isNotNull();
        assertThat(stageEvent.at("/payload/rejectReasonName").asText()).isEqualTo(needsComment.getName());
        assertThat(stageEvent.at("/payload/rejectComment").asText()).isEqualTo("Yunusobodda emas");

        // Sabab keyin nofaol qilinsa ham tarixda nomi ko'rinadi
        inTx(() -> {
            LeadRejectReason r = reasonRepository.findById(needsComment.getId()).orElseThrow();
            r.setIsActive(false);
            reasonRepository.save(r);
        });
        history = json(mvc.perform(get("/api/leads/" + id + "/history").with(as(sm))).andExpect(status().isOk()))
            .get("data");
        boolean found = false;
        for (JsonNode h : history) {
            found |= needsComment.getName().equals(h.path("rejectReasonName").asText());
        }
        assertThat(found).isTrue();
        // ...lekin yangi rad etishda tanlanmaydi
        patchStatus(sm, id, Map.of("status", "REJECTED", "rejectReasonId", needsComment.getId(), "rejectComment", "a"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.inactive"));
    }

    // ── Kanban tez qo'shish: POST /api/leads ────────────────────────────

    @Test
    void kanbanQuickAdd_intoRejectedColumn_requiresReason() throws Exception {
        mvc.perform(post("/api/leads").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Tez rad\",\"phone\":\"+998901234567\",\"status\":\"REJECTED\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectReason.required"));
        mvc.perform(post("/api/leads").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Tez rad\",\"phone\":\"+998901234567\",\"status\":\"REJECTED\","
                    + "\"rejectReasonId\":" + plain.getId() + "}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.status").value("REJECTED"))
            .andExpect(jsonPath("$.data.rejectReasonId").value(plain.getId()));
        // Boshqa bosqichga — sabab kerak emas, berilsa ham yozilmaydi
        mvc.perform(post("/api/leads").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Tez yangi\",\"phone\":\"+998901234568\",\"status\":\"NEW\","
                    + "\"rejectReasonId\":" + plain.getId() + "}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.rejectReasonId").doesNotExist());
    }

    // ── Ommaviy: POST /bulk-status ──────────────────────────────────────

    @Test
    void bulk_rejectRequiresReason_requestLevel_scope_skipped() throws Exception {
        User other = newUser(UserRole.SALES_MANAGER);
        Long a = lead("NEW", sm);
        Long b = lead("CONTACTED", sm);
        Long already = lead("REJECTED", sm);
        Long foreign = lead("NEW", other);

        String ids = "[" + a + "," + b + "," + already + "," + foreign + "]";
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":" + ids + ",\"status\":\"REJECTED\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectReason.required"));
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":" + ids + ",\"status\":\"REJECTED\",\"rejectReasonId\":"
                    + needsComment.getId() + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectComment.required"));
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":" + ids + ",\"status\":\"REJECTED\",\"rejectReasonId\":" + inactive.getId() + "}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.inactive"));
        assertThat(reload(a).getStatus()).isEqualTo("NEW");
        assertThat(reload(b).getStatus()).isEqualTo("CONTACTED");

        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":" + ids + ",\"status\":\"REJECTED\",\"rejectReasonId\":"
                    + needsComment.getId() + ",\"rejectComment\":\"Uzoq\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.requested").value(4))
            .andExpect(jsonPath("$.data.updated").value(2))
            .andExpect(jsonPath("$.data.skipped").value(1))
            .andExpect(jsonPath("$.data.failed[0].leadId").value(foreign))
            .andExpect(jsonPath("$.data.failed[0].reason").value("lead.notFound"));
        for (Long id : List.of(a, b)) {
            Lead l = reload(id);
            assertThat(l.getStatus()).isEqualTo("REJECTED");
            assertThat(l.getRejectReason().getId()).isEqualTo(needsComment.getId());
            assertThat(l.getRejectComment()).isEqualTo("Uzoq");
        }
        assertThat(reload(foreign).getStatus()).isEqualTo("NEW");

        // Konvert bosqichiga ommaviy — 400; hajm cheklovi
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":[" + a + "],\"status\":\"CONVERTED_ONLINE\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":[],\"status\":\"NEW\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.bulkStatus.size"));

        // REJECTED dan ommaviy chiqarish — sabab tozalanadi
        mvc.perform(post("/api/leads/bulk-status").with(as(sm)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"leadIds\":[" + a + "],\"status\":\"CONTACTED\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.updated").value(1));
        assertThat(reload(a).getRejectReason()).isNull();
    }

    // ── TASK 1: toifalar ────────────────────────────────────────────────

    @Test
    void stageCategories_inEnumsAndStages_andKindRules() throws Exception {
        JsonNode cats = json(mvc.perform(get("/api/enums/lead-stage-categories").with(as(sm)))
            .andExpect(status().isOk())).get("data");
        List<String> values = new ArrayList<>();
        cats.forEach(c -> {
            values.add(c.get("value").asText());
            assertThat(c.get("label").asText()).isNotBlank();
            assertThat(c.get("color").asText()).isNotBlank();
        });
        assertThat(values).containsExactly("ACTIVE", "WON", "LOST", "OTHER");

        JsonNode stages = json(mvc.perform(get("/api/lead-stages").with(as(sm))).andExpect(status().isOk())).get("data");
        Map<String, String> byCode = new java.util.HashMap<>();
        Map<String, Long> idByCode = new java.util.HashMap<>();
        stages.forEach(s -> {
            byCode.put(s.get("code").asText(), s.get("category").asText());
            idByCode.put(s.get("code").asText(), s.get("id").asLong());
        });
        assertThat(byCode).containsEntry("NEW", "ACTIVE").containsEntry("CONTACTED", "ACTIVE")
            .containsEntry("ONLINE_PAID", "WON").containsEntry("OFFLINE_PAID", "WON")
            .containsEntry("CONVERTED_ONLINE", "WON").containsEntry("CONVERTED_OFFLINE", "WON")
            .containsEntry("REJECTED", "LOST");

        // REJECTED toifasini o'zgartirib bo'lmaydi; OPEN bosqichga LOST berib bo'lmaydi; OTHER — mumkin
        String base = "\"nameUz\":\"X\",\"nameRu\":\"X\",\"nameEn\":\"X\",\"color\":\"info\"";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/lead-stages/" + idByCode.get("REJECTED")).with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"category\":\"ACTIVE\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadStage.category.invalid"));
        mvc.perform(post("/api/lead-stages").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{" + base + ",\"category\":\"LOST\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadStage.category.invalid"));
        JsonNode created = json(mvc.perform(post("/api/lead-stages").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{" + base.replace("\"X\"", "\"Vakansiya " + System.nanoTime() + "\"")
                    + ",\"category\":\"OTHER\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.category").value("OTHER")));
        // Boshqa testlarning bosqichlar ro'yxati o'zgarmasin
        mvc.perform(delete("/api/lead-stages/" + created.at("/data/id").asLong()).with(as(admin)))
            .andExpect(status().isOk());
    }
}
