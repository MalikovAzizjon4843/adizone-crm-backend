package com.crm.security;

import com.crm.entity.AuditLog;
import com.crm.entity.CallDevice;
import com.crm.entity.CallRecording;
import com.crm.entity.Lead;
import com.crm.entity.LeadComment;
import com.crm.entity.PhoneCall;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.repository.AuditLogRepository;
import com.crm.repository.CallDeviceRepository;
import com.crm.repository.CallRecordingRepository;
import com.crm.repository.LeadCommentRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.PhoneCallRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TASK 3: lid "Lenta"si — {@code GET /api/leads/{id}/timeline?before=&limit=}: har hodisa turi, tartib (eng yangisi
 * tepada), kursor (bir xil vaqtli hodisalar ham yo'qolmaydi / takrorlanmaydi), ruxsat (TASK 1) va eski shakl.
 */
class LeadFeedTest extends Phase5ItBase {

    @Autowired LeadRepository leadRepository;
    @Autowired LeadCommentRepository commentRepository;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired PhoneCallRepository callRepository;
    @Autowired CallRecordingRepository recordingRepository;
    @Autowired CallDeviceRepository deviceRepository;
    @Autowired ObjectMapper objectMapper;

    private User sa;
    private User sm;
    private User smOther;

    @BeforeEach
    void setUp() {
        sa = newUser(UserRole.SUPER_ADMIN);
        sm = newUser(UserRole.SALES_MANAGER);
        smOther = newUser(UserRole.SALES_MANAGER);
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString());
    }

    private long id(ResultActions r) throws Exception {
        return json(r).get("data").get("id").asLong();
    }

    private JsonNode feed(User as, Long leadId, String... params) throws Exception {
        var req = get("/api/leads/" + leadId + "/timeline").with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return json(mvc.perform(req).andExpect(status().isOk())).get("data");
    }

    private ResultActions send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
                               User as, String body) throws Exception {
        return mvc.perform(b.with(as(as)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static Set<String> types(JsonNode items) {
        Set<String> out = new HashSet<>();
        items.forEach(n -> out.add(n.get("type").asText()));
        return out;
    }

    private static List<JsonNode> ofType(JsonNode items, String type) {
        List<JsonNode> out = new ArrayList<>();
        items.forEach(n -> {
            if (type.equals(n.get("type").asText())) {
                out.add(n);
            }
        });
        return out;
    }

    private Long call(User owner, Long leadId, LocalDateTime at, String direction, int duration) {
        return inTx(() -> {
            CallDevice device = deviceRepository.findByRevokedAtIsNull().stream()
                .filter(d -> d.getUserId().equals(owner.getId())).findFirst()
                .orElseGet(() -> deviceRepository.save(CallDevice.builder().userId(owner.getId())
                    .deviceUid("feed-" + UUID.randomUUID()).tokenHash((UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""))
                    .syncMode(CallDevice.SyncMode.ALL)
                    .createdAt(LocalDateTime.now()).build()));
            return callRepository.save(PhoneCall.builder().deviceId(device.getId()).userId(owner.getId())
                .direction(PhoneCall.Direction.valueOf(direction)).phoneRaw("+998901234500")
                .phoneNormalized("998901234500").startedAt(at).durationSec(duration)
                .deviceCallKey("k-" + UUID.randomUUID()).contactType(PhoneCall.ContactType.LEAD).leadId(leadId)
                .resultCode(PhoneCall.ResultCode.TALKED).resultAt(at.plusMinutes(1)).resultBy(owner.getId())
                .note("Ertaga keladi")
                .createdAt(LocalDateTime.now()).build()).getId();
        });
    }

    /** {@code @Audited} asinxron (afterCommit + @Async) — lenta audit hodisalari paydo bo'lishini kutamiz. */
    private JsonNode awaitTypes(User as, Long leadId, Set<String> expected) throws Exception {
        JsonNode items = null;
        for (int i = 0; i < 100; i++) {
            items = feed(as, leadId, "limit", "200").get("items");
            if (types(items).containsAll(expected)) {
                return items;
            }
            Thread.sleep(50);
        }
        return items;
    }

    @Test
    void allEventTypes_fromEverySource_newestFirst() throws Exception {
        long leadId = id(send(post("/api/leads"), sa,
            "{\"fullName\":\"Lenta Lid\",\"phone\":\"+998901234500\",\"source\":\"INSTAGRAM\",\"status\":\"NEW\"}")
            .andExpect(status().isCreated()));
        send(patch("/api/leads/" + leadId + "/assign"), sa, "{\"userId\":" + sm.getId() + "}")
            .andExpect(status().isOk());
        send(patch("/api/leads/" + leadId + "/amount"), sa, "{\"amount\":500000}").andExpect(status().isOk());
        long taskId = id(send(post("/api/tasks"), sa,
            "{\"title\":\"Qo'ng'iroq qilish\",\"dueAt\":\"2030-01-10T10:00:00\",\"leadId\":" + leadId + "}")
            .andExpect(status().isCreated()));
        send(patch("/api/tasks/" + taskId + "/postpone"), sa, "{\"dueAt\":\"2030-01-12T11:00:00\"}")
            .andExpect(status().isOk());
        send(patch("/api/tasks/" + taskId + "/complete"), sa,
            "{\"result\":\"Gaplashildi\",\"nextTask\":{\"title\":\"Keyingi\",\"dueAt\":\"2030-03-01T10:00:00\"}}")
            .andExpect(status().isOk());
        send(post("/api/leads/" + leadId + "/comments"), sa, "{\"text\":\"Eski izoh\"}").andExpect(status().isCreated());
        send(post("/api/leads/" + leadId + "/notes"), sm, "{\"text\":\"Yangi eslatma\"}").andExpect(status().isCreated());
        send(patch("/api/leads/" + leadId + "/status"), sa,
            "{\"status\":\"CONTACTED\",\"nextTask\":{\"title\":\"Yana\",\"dueAt\":\"2030-02-01T10:00:00\","
                + "\"assigneeId\":" + sm.getId() + "}}")
            .andExpect(status().isOk());
        Long myCall = call(sm, leadId, LocalDateTime.now().minusMinutes(5), "OUT", 95);
        Long foreignCall = call(smOther, leadId, LocalDateTime.now().minusMinutes(4), "IN", 30);
        Long recordingId = inTx(() -> recordingRepository.save(CallRecording.builder().callId(myCall)
            .path("calls/x.m4a").mime("audio/mp4").sizeBytes(10).durationSec(95).sha256("0".repeat(64))
            .uploadedAt(LocalDateTime.now()).build()).getId());
        long studentId = json(send(post("/api/leads/" + leadId + "/convert"), sa, "{\"studyFormat\":\"OFFLINE\"}")
            .andExpect(status().isCreated())).get("data").get("id").asLong();

        Set<String> all = Set.of("CREATED", "STAGE_CHANGED", "ASSIGNEE_CHANGED", "FIELD_CHANGED", "COMMENT", "NOTE",
            "TASK_CREATED", "TASK_DONE", "TASK_RESCHEDULED", "CALL", "CONVERTED");
        JsonNode items = awaitTypes(sa, leadId, all);
        assertThat(types(items)).containsAll(all);

        // Tartib: at DESC (eng yangisi tepada)
        LocalDateTime prev = null;
        for (JsonNode n : items) {
            LocalDateTime at = LocalDateTime.parse(n.get("at").asText());
            if (prev != null) {
                assertThat(at).isBeforeOrEqualTo(prev);
            }
            prev = at;
            assertThat(n.get("id").asText()).isNotBlank();
            assertThat(n.has("payload")).isTrue();
        }

        JsonNode created = ofType(items, "CREATED").get(0);
        assertThat(created.get("payload").get("origin").asText()).isEqualTo("STAFF");
        assertThat(created.get("payload").get("source").asText()).isEqualTo("INSTAGRAM");
        assertThat(created.get("actor").get("id").asLong()).isEqualTo(sa.getId());

        JsonNode assignee = ofType(items, "ASSIGNEE_CHANGED").get(0);
        assertThat(assignee.get("payload").get("to").asText()).contains("SALES_MANAGER");
        assertThat(assignee.get("actor").get("id").asLong()).isEqualTo(sa.getId());

        JsonNode amount = ofType(items, "FIELD_CHANGED").stream()
            .filter(n -> "amount".equals(n.get("payload").get("field").asText())).findFirst().orElseThrow();
        assertThat(amount.get("payload").get("old").isNull()).isTrue();
        assertThat(new java.math.BigDecimal(amount.get("payload").get("new").asText())).isEqualByComparingTo("500000");

        JsonNode stage = ofType(items, "STAGE_CHANGED").get(0);
        assertThat(stage.get("payload").get("from").asText()).isIn("NEW", "CONTACTED");
        assertThat(stage.get("payload").get("toLabel").isNull()).isFalse();

        JsonNode resched = ofType(items, "TASK_RESCHEDULED").get(0);
        assertThat(resched.get("payload").get("taskId").asLong()).isEqualTo(taskId);
        assertThat(resched.get("payload").get("from").asText()).startsWith("2030-01-10T10:00");
        assertThat(resched.get("payload").get("to").asText()).startsWith("2030-01-12T11:00");

        JsonNode done = ofType(items, "TASK_DONE").get(0);
        assertThat(done.get("payload").get("result").asText()).isEqualTo("Gaplashildi");
        assertThat(ofType(items, "TASK_CREATED").stream()
            .anyMatch(n -> n.get("payload").get("taskId").asLong() == taskId
                && n.get("payload").get("dueAt").asText().startsWith("2030-01-12T11:00"))).isTrue();

        assertThat(ofType(items, "COMMENT").stream()
            .anyMatch(n -> "Eski izoh".equals(n.get("payload").get("text").asText()))).isTrue();
        JsonNode note = ofType(items, "NOTE").get(0);
        assertThat(note.get("payload").get("text").asText()).isEqualTo("Yangi eslatma");
        assertThat(note.get("actor").get("id").asLong()).isEqualTo(sm.getId());

        // SA ikkala qo'ng'iroqni ko'radi; yozuv id si — faqat yozilganida
        List<JsonNode> calls = ofType(items, "CALL");
        assertThat(calls).hasSize(2);
        JsonNode mine = calls.stream().filter(n -> n.get("payload").get("callId").asLong() == myCall).findFirst()
            .orElseThrow();
        assertThat(mine.get("payload").get("direction").asText()).isEqualTo("OUT");
        assertThat(mine.get("payload").get("durationSec").asInt()).isEqualTo(95);
        assertThat(mine.get("payload").get("resultCode").asText()).isEqualTo("TALKED");
        assertThat(mine.get("payload").get("note").asText()).isEqualTo("Ertaga keladi");
        assertThat(mine.get("payload").get("recordingId").asLong()).isEqualTo(recordingId);
        assertThat(mine.get("actor").get("id").asLong()).isEqualTo(sm.getId());
        assertThat(mine.get("actor").get("name").asText()).isNotBlank();
        assertThat(calls.stream().filter(n -> n.get("payload").get("callId").asLong() == foreignCall)
            .findFirst().orElseThrow().get("payload").get("recordingId").isNull()).isTrue();

        JsonNode converted = ofType(items, "CONVERTED").get(0);
        assertThat(converted.get("payload").get("studentId").asLong()).isEqualTo(studentId);

        // Sotuvchi (lid uniki): lenta ochiladi, lekin qo'ng'iroqlardan faqat o'ziniki (calls moduli qoidasi)
        JsonNode smItems = feed(sm, leadId, "limit", "200").get("items");
        assertThat(ofType(smItems, "CALL")).hasSize(1);
        assertThat(ofType(smItems, "CALL").get(0).get("payload").get("callId").asLong()).isEqualTo(myCall);
        // Begona sotuvchi — 404
        mvc.perform(get("/api/leads/" + leadId + "/timeline").with(as(smOther))).andExpect(status().isNotFound());
    }

    @Test
    void cursor_pagesThroughTies_withoutGapsOrDuplicates() throws Exception {
        Long leadId = inTx(() -> leadRepository.save(Lead.builder().fullName("Kursor").phone("+998901230000")
            .status("NEW").assignedUser(userRepository.findById(sm.getId()).orElseThrow())
            .converted(false).build()).getId());
        // Izohlar lid yaratilganidan KEYIN (CREATED eng eskisi bo'lib qolsin)
        LocalDateTime base = java.time.LocalDate.now().plusDays(2).atTime(10, 0);
        // 7 ta izoh: to'rttasi (0, 1, 2, 5) AYNI bir vaqtda — kursor id bo'yicha ajratishi kerak
        for (int i = 0; i < 7; i++) {
            LocalDateTime at = i < 3 ? base.plusHours(5) : base.plusHours(i);
            int n = i;
            inTx(() -> commentRepository.save(LeadComment.builder()
                .lead(leadRepository.findById(leadId).orElseThrow())
                .author(userRepository.findById(sm.getId()).orElseThrow())
                .text("Izoh " + n).createdAt(at).build()));
        }

        JsonNode full = feed(sm, leadId, "limit", "200");
        assertThat(full.get("hasMore").asBoolean()).isFalse();
        assertThat(full.get("nextBefore").isNull()).isTrue();
        assertThat(full.get("openTasks").isArray()).isTrue();
        List<String> expected = new ArrayList<>();
        full.get("items").forEach(n -> expected.add(n.get("id").asText()));
        assertThat(expected).hasSize(8);                         // 7 izoh + CREATED
        assertThat(full.get("items").get(expected.size() - 1).get("type").asText()).isEqualTo("CREATED");

        List<String> paged = new ArrayList<>();
        String before = null;
        int pages = 0;
        do {
            JsonNode page = before == null ? feed(sm, leadId, "limit", "3") : feed(sm, leadId, "limit", "3", "before", before);
            page.get("items").forEach(n -> paged.add(n.get("id").asText()));
            assertThat(page.get("items").size()).isLessThanOrEqualTo(3);
            if (pages > 0) {
                assertThat(page.get("openTasks").isNull()).isTrue();   // faqat birinchi sahifada
            }
            before = page.get("hasMore").asBoolean() ? page.get("nextBefore").asText() : null;
            pages++;
        } while (before != null && pages < 10);
        assertThat(pages).isEqualTo(3);
        assertThat(paged).containsExactlyElementsOf(expected);

        // ISO vaqt bilan: shu vaqtdan QAT'IY oldingilar (base+5h dagilar kirmaydi)
        JsonNode older = feed(sm, leadId, "before", base.plusHours(5).toString(), "limit", "50");
        List<String> olderTexts = new ArrayList<>();
        older.get("items").forEach(n -> {
            if ("COMMENT".equals(n.get("type").asText())) {
                olderTexts.add(n.get("payload").get("text").asText());
            }
        });
        assertThat(olderTexts).containsExactly("Izoh 4", "Izoh 3");

        mvc.perform(get("/api/leads/" + leadId + "/timeline").param("before", "kursor-emas!").with(as(sm)))
            .andExpect(status().isBadRequest());
        // limit chegaralari: 0 → 1
        assertThat(feed(sm, leadId, "limit", "0").get("items").size()).isEqualTo(1);
    }

    @Test
    void auditBased_events_parsedFromDetailsJson() throws Exception {
        Long leadId = inTx(() -> leadRepository.save(Lead.builder().fullName("Audit").phone("+998901230001")
            .status("NEW").converted(false).build()).getId());
        inTx(() -> auditLogRepository.save(AuditLog.builder().createdAt(LocalDateTime.of(2026, 11, 2, 9, 0))
            .userId(sa.getId()).username(sa.getUsername()).action("UPDATE").entityType("Lead").entityId(leadId)
            .detailsJson("{\"changes\":[{\"field\":\"phone\",\"old\":\"+998900000000\",\"new\":\"+998901230001\"},"
                + "{\"field\":\"fullName\",\"old\":\"Audi\",\"new\":\"Audit\"},"
                + "{\"field\":\"status\",\"old\":\"NEW\",\"new\":\"CONTACTED\"}]}").build()));
        inTx(() -> auditLogRepository.save(AuditLog.builder().createdAt(LocalDateTime.of(2026, 11, 2, 9, 5))
            .userId(sa.getId()).username(sa.getUsername()).action("UPDATE").entityType("Lead").entityId(leadId)
            .detailsJson("buzilgan json").build()));

        JsonNode items = feed(sa, leadId, "limit", "50").get("items");
        List<JsonNode> fields = ofType(items, "FIELD_CHANGED");
        assertThat(fields).hasSize(2);                           // status — STAGE_CHANGED manbasidan, bu yerda emas
        assertThat(fields.stream().map(n -> n.get("payload").get("field").asText()).toList())
            .containsExactlyInAnyOrder("phone", "fullName");
        JsonNode phone = fields.stream().filter(n -> "phone".equals(n.get("payload").get("field").asText()))
            .findFirst().orElseThrow();
        assertThat(phone.get("payload").get("old").asText()).isEqualTo("+998900000000");
        assertThat(phone.get("actor").get("name").asText()).isEqualTo("Test SUPER_ADMIN");
    }

    @Test
    void legacyPageShape_unchanged_forCurrentFrontend() throws Exception {
        Long leadId = inTx(() -> leadRepository.save(Lead.builder().fullName("Eski").phone("+998901230002")
            .status("NEW").converted(false).build()).getId());
        mvc.perform(get("/api/leads/" + leadId + "/timeline").param("page", "0").param("size", "50").with(as(sa)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.page.pageNumber").value(0))
            .andExpect(jsonPath("$.data.items[0].type").value("LEAD_CREATED"))
            .andExpect(jsonPath("$.data.hasMore").doesNotExist());
        mvc.perform(get("/api/leads/" + leadId + "/timeline").with(as(sa)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.items[0].type").value("CREATED"))
            .andExpect(jsonPath("$.data.hasMore").value(false))
            .andExpect(jsonPath("$.data.page").doesNotExist());
    }
}
