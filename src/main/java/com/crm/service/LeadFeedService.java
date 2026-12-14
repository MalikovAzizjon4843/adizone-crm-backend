package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.dto.response.LeadFeedResponse;
import com.crm.dto.response.LeadStatusHistoryResponse;
import com.crm.dto.response.TaskResponse;
import com.crm.entity.AuditLog;
import com.crm.entity.CallRecording;
import com.crm.entity.Lead;
import com.crm.entity.LeadComment;
import com.crm.entity.LeadNote;
import com.crm.entity.PhoneCall;
import com.crm.entity.Student;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.TaskStatus;
import com.crm.exception.BadRequestException;
import com.crm.repository.AuditLogRepository;
import com.crm.repository.CallRecordingRepository;
import com.crm.repository.LeadCommentRepository;
import com.crm.repository.LeadNoteRepository;
import com.crm.repository.LeadStatusHistoryRepository;
import com.crm.repository.MetaLeadFormRepository;
import com.crm.repository.PhoneCallRepository;
import com.crm.repository.TaskRepository;
import com.crm.repository.UserRepository;
import com.crm.util.SourceCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Lid "Lenta"si (amoCRM'dagi kabi) — bitta xronologik oqim, kursor bilan
 * ({@code GET /api/leads/{id}/timeline?before=&limit=}).
 *
 * <p>Manbalar: {@code leads} (CREATED, CONVERTED), {@code lead_status_history}, {@code lead_comments},
 * {@code lead_notes}, {@code tasks}, {@code calls} + {@code call_recordings}, {@code audit_logs} (mas'ul almashuvi,
 * maydon o'zgarishlari, vazifa muddati ko'chirilishi). Har manba bitta so'rov; birlashtirish va saralash xotirada —
 * bitta lid uchun yozuvlar o'nlab-yuzlab ({@link LeadTimelineService} bilan bir xil yondashuv).
 *
 * <p>Tartib: {@code at DESC, id DESC} (id — barqaror satr kalit), shuning uchun kursor {@code (at, id)} juftligi va
 * bir xil vaqtdagi hodisalar sahifalar orasida yo'qolmaydi / takrorlanmaydi.
 *
 * <p>Ruxsat: {@link LeadAccessService#requireVisibleLead} (begona lid — 404). Qo'ng'iroqlar uchun calls modulining
 * mavjud qoidasi saqlanadi: SALES_MANAGER faqat O'Z qo'ng'iroqlarini ko'radi (yozuvni ham faqat o'zinikini ocha oladi).
 *
 * <p>Audit {@code app.audit.retention-days} (180) kun saqlanadi — eski lidda ASSIGNEE_CHANGED / FIELD_CHANGED /
 * TASK_RESCHEDULED bo'lmasligi normal.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LeadFeedService {

    public static final String TYPE_CREATED = "CREATED";
    public static final String TYPE_STAGE_CHANGED = "STAGE_CHANGED";
    public static final String TYPE_ASSIGNEE_CHANGED = "ASSIGNEE_CHANGED";
    public static final String TYPE_FIELD_CHANGED = "FIELD_CHANGED";
    public static final String TYPE_COMMENT = "COMMENT";
    public static final String TYPE_NOTE = "NOTE";
    public static final String TYPE_TASK_CREATED = "TASK_CREATED";
    public static final String TYPE_TASK_DONE = "TASK_DONE";
    /** Natijasiz yopilgan vazifa (bekor / lid yopilgani) — TASK_DONE dan ajratiladi. */
    public static final String TYPE_TASK_CANCELLED = "TASK_CANCELLED";
    public static final String TYPE_TASK_RESCHEDULED = "TASK_RESCHEDULED";
    public static final String TYPE_CALL = "CALL";
    public static final String TYPE_CONVERTED = "CONVERTED";

    /** CREATED.payload.origin qiymatlari. */
    public static final String ORIGIN_META = "META";
    public static final String ORIGIN_IMPORT = "IMPORT";
    public static final String ORIGIN_CALL = "PHONE_CALL";
    public static final String ORIGIN_STAFF = "STAFF";
    public static final String ORIGIN_PUBLIC_FORM = "PUBLIC_FORM";

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 200;

    private static final String ACTOR_META = "Meta Lead Ads";
    private static final String CHANGES_KEY = "changes";
    private static final String FIELD_KEY = "field";
    private static final String OLD_KEY = "old";
    private static final String NEW_KEY = "new";
    private static final String ASSIGNED_USER_FIELD = "assignedUser";
    private static final String DUE_AT_FIELD = "dueAt";

    /** Alohida hodisa bo'lib chiqadigan yoki texnik o'zgarishlar — FIELD_CHANGED ga tushmaydi. */
    private static final Set<String> NON_FIELD_CHANGES =
        Set.of("status", ASSIGNED_USER_FIELD, "autoTasksReassigned", "tasksCancelled");

    /** Sanasi yo'q hodisa (buzilgan ma'lumot) — eng eskisi sifatida, kursorda {@code MIN}. */
    private static final LocalDateTime NO_TIME = LocalDateTime.MIN;
    private static final String NO_TIME_TOKEN = "MIN";

    private static final Comparator<Draft> NEWEST_FIRST = Comparator
        .comparing((Draft d) -> d.sortAt(), Comparator.reverseOrder())
        .thenComparing(d -> d.id, Comparator.reverseOrder());

    private final LeadAccessService leadAccessService;
    private final TaskRepository taskRepository;
    private final AuditLogRepository auditLogRepository;
    private final LeadCommentRepository leadCommentRepository;
    private final LeadNoteRepository leadNoteRepository;
    private final LeadStatusHistoryRepository leadStatusHistoryRepository;
    private final PhoneCallRepository phoneCallRepository;
    private final CallRecordingRepository callRecordingRepository;
    private final UserRepository userRepository;
    private final MetaLeadFormRepository metaLeadFormRepository;
    private final LeadService leadService;
    private final TaskService taskService;
    private final ObjectMapper objectMapper;
    private final TargetologPolicy targetologPolicy;

    /**
     * @param before {@code nextBefore} (oldingi javobdan) yoki ISO sana/vaqt ({@code 2026-12-01},
     *               {@code 2026-12-01T10:00:00}) — shundan QAT'IY oldingi hodisalar; bo'sh — eng yangisidan
     * @param limit  1..200, standart 50
     */
    @Transactional(readOnly = true)
    public LeadFeedResponse getFeed(Long leadId, String before, Integer limit) {
        Cursor cursor = Cursor.parse(before);
        int size = limit == null ? DEFAULT_LIMIT : Math.min(Math.max(limit, 1), MAX_LIMIT);

        Lead lead = leadAccessService.requireVisibleLead(leadId);
        LeadScope scope = leadAccessService.currentScope();

        List<Task> tasks = taskRepository.findByLeadIdOrdered(leadId);
        List<Draft> drafts = new ArrayList<>();
        addCreated(drafts, lead);
        addConverted(drafts, lead);
        addStages(drafts, leadService.toHistoryResponses(
            leadStatusHistoryRepository.findByLead_IdOrderByChangedAtDesc(leadId)));
        addComments(drafts, leadCommentRepository.findByLeadIdOrderByCreatedAtDesc(leadId));
        addNotes(drafts, leadNoteRepository.findByLead_IdOrderByCreatedAtDesc(leadId));
        addTasks(drafts, tasks);
        addLeadAudit(drafts, auditLogRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc("Lead", leadId));
        if (!tasks.isEmpty()) {
            Map<Long, Task> byId = tasks.stream().collect(Collectors.toMap(Task::getId, Function.identity()));
            addReschedules(drafts, auditLogRepository.findByEntityTypeAndEntityIdIn("Task", byId.keySet()), byId);
        }
        // V103: TARGETOLOG — qo'ng'iroqlar (va yozuvlari) lentada yo'q
        if (!targetologPolicy.isCurrent()) {
            List<PhoneCall> calls = phoneCallRepository.findByLeadIdOrderByStartedAtDesc(leadId).stream()
                .filter(c -> scope.isAll() || Objects.equals(c.getUserId(), scope.userId()))
                .toList();
            addCalls(drafts, calls);
        }

        drafts.sort(NEWEST_FIRST);
        List<Draft> older = cursor == null ? drafts : drafts.stream().filter(cursor::isBefore).toList();
        boolean hasMore = older.size() > size;
        List<Draft> page = older.subList(0, Math.min(size, older.size()));

        Map<Long, String> names = resolveNames(page);
        List<LeadFeedResponse.Event> items = page.stream().map(d -> d.toEvent(names)).toList();
        String nextBefore = hasMore && !page.isEmpty() ? Cursor.encode(page.get(page.size() - 1)) : null;
        return new LeadFeedResponse(items, nextBefore, hasMore, cursor == null ? openTasks(tasks) : null);
    }

    // ── Manbalar ────────────────────────────────────────────────────────

    private void addCreated(List<Draft> out, Lead lead) {
        Map<String, Object> p = new LinkedHashMap<>();
        String origin = origin(lead);
        p.put("origin", origin);
        p.put("source", lead.getSource());
        p.put("fullName", lead.getFullName());
        p.put("phone", targetologPolicy.phone(lead.getPhone()));
        p.put("course", lead.getCourse());
        p.put("format", lead.getFormat());
        if (ORIGIN_META.equals(origin) || lead.getMetaFormId() != null) {
            p.put("formId", lead.getMetaFormId());
            p.put("formName", lead.getMetaFormId() == null ? null
                : metaLeadFormRepository.findByFormId(lead.getMetaFormId()).map(f -> f.getName()).orElse(null));
            JsonNode raw = readJson(lead.getMetaRawJson());
            p.put("campaignId", text(raw, "campaign_id"));
            p.put("campaignName", text(raw, "campaign_name"));
            p.put("adsetId", text(raw, "adset_id"));
            p.put("adId", text(raw, "ad_id"));
            p.put("platform", text(raw, "platform"));
        }
        if (lead.getImportBatch() != null) {
            p.put("importBatch", lead.getImportBatch());
        }
        Draft d = new Draft("lead:" + lead.getId() + ":created", TYPE_CREATED, lead.getCreatedAt(),
            idOf(lead.getCreatedBy()), p);
        d.actorName = ORIGIN_META.equals(origin) && lead.getCreatedBy() == null ? ACTOR_META : nameOf(lead.getCreatedBy());
        out.add(d);
    }

    /** Lid qayerdan tug'ilgani — {@code createdBy}/{@code source}/Meta/import belgilaridan. */
    static String origin(Lead lead) {
        if (lead.getMetaLeadgenId() != null) {
            return ORIGIN_META;
        }
        if (lead.getImportBatch() != null) {
            return ORIGIN_IMPORT;
        }
        if (SourceCatalog.PHONE_CALL.equalsIgnoreCase(String.valueOf(lead.getSource()))) {
            return ORIGIN_CALL;
        }
        return lead.getCreatedBy() != null ? ORIGIN_STAFF : ORIGIN_PUBLIC_FORM;
    }

    private void addConverted(List<Draft> out, Lead lead) {
        Student student = lead.getStudent();
        if (student == null) {
            return;
        }
        LocalDateTime at = lead.getConvertedAt() != null ? lead.getConvertedAt() : student.getCreatedAt();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("studentId", student.getId());
        p.put("studentName", ((nz(student.getFirstName()) + " " + nz(student.getLastName())).trim()));
        Draft d = new Draft("lead:" + lead.getId() + ":converted", TYPE_CONVERTED, at, idOf(student.getCreatedBy()), p);
        d.actorName = nameOf(student.getCreatedBy());
        out.add(d);
    }

    private void addStages(List<Draft> out, List<LeadStatusHistoryResponse> rows) {
        for (LeadStatusHistoryResponse row : rows) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("from", row.getFromStatus());
            p.put("fromLabel", row.getFromStatusLabel());
            p.put("to", row.getToStatus());
            p.put("toLabel", row.getToStatusLabel());
            p.put("note", row.getNote());
            // V95: REJECTED ga o'tishdagi sabab — lid keyin boshqa bosqichga o'tsa ham shu yozuvda qoladi
            p.put("rejectReasonId", row.getRejectReasonId());
            p.put("rejectReasonName", row.getRejectReasonName());
            p.put("rejectComment", row.getRejectComment());
            p.put("daysInPrevious", row.getDaysInPreviousStatus());
            Draft d = new Draft("status:" + row.getId(), TYPE_STAGE_CHANGED, row.getChangedAt(), row.getChangedById(), p);
            d.actorName = row.getChangedByName();
            out.add(d);
        }
    }

    private void addComments(List<Draft> out, List<LeadComment> comments) {
        for (LeadComment c : comments) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("commentId", c.getId());
            p.put("text", c.getText());
            p.put("statusAtComment", c.getStatusAtComment());
            Draft d = new Draft("comment:" + c.getId(), TYPE_COMMENT, c.getCreatedAt(), idOf(c.getAuthor()), p);
            d.actorName = nameOf(c.getAuthor());
            out.add(d);
        }
    }

    private void addNotes(List<Draft> out, List<LeadNote> notes) {
        for (LeadNote n : notes) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("noteId", n.getId());
            p.put("text", n.getText());
            p.put("editable", true);
            p.put("updatedAt", n.getUpdatedAt());
            Draft d = new Draft("note:" + n.getId(), TYPE_NOTE, n.getCreatedAt(), idOf(n.getCreatedBy()), p);
            d.actorName = nameOf(n.getCreatedBy());
            out.add(d);
        }
    }

    /** Bitta vazifa: TASK_CREATED va (yopilgan bo'lsa) TASK_DONE / TASK_CANCELLED. */
    private void addTasks(List<Draft> out, List<Task> tasks) {
        for (Task t : tasks) {
            Map<String, Object> p = taskBase(t);
            p.put("description", t.getDescription());
            p.put("dueAt", t.getDueAt());
            p.put("allDay", Boolean.TRUE.equals(t.getAllDay()));
            p.put("assignee", t.getAssignedTo() == null ? null
                : new LeadFeedResponse.Actor(t.getAssignedTo().getId(), nameOf(t.getAssignedTo())));
            p.put("autoCreated", Boolean.TRUE.equals(t.getAutoCreated()));
            p.put("status", t.getStatus() != null ? t.getStatus().name() : null);
            Draft created = new Draft("task:" + t.getId() + ":created", TYPE_TASK_CREATED, t.getCreatedAt(),
                idOf(t.getCreatedBy()), p);
            created.actorName = nameOf(t.getCreatedBy());
            out.add(created);

            if (t.getStatus() == TaskStatus.DONE || t.getStatus() == TaskStatus.CANCELLED) {
                boolean done = t.getStatus() == TaskStatus.DONE;
                Map<String, Object> cp = taskBase(t);
                cp.put("result", t.getResult());
                Draft closed = new Draft("task:" + t.getId() + (done ? ":done" : ":cancelled"),
                    done ? TYPE_TASK_DONE : TYPE_TASK_CANCELLED, t.getCompletedAt(), idOf(t.getCompletedBy()), cp);
                closed.actorName = nameOf(t.getCompletedBy());
                out.add(closed);
            }
        }
    }

    private static Map<String, Object> taskBase(Task t) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("taskId", t.getId());
        p.put("title", t.getTitle());
        p.put("taskType", t.getType() != null ? t.getType().name() : null);
        p.put("taskTypeLabel", t.getType() != null ? t.getType().getLabel() : null);
        return p;
    }

    /** Lid audit yozuvlari: ASSIGN → ASSIGNEE_CHANGED; qolgan amallardagi maydon o'zgarishlari → FIELD_CHANGED. */
    private void addLeadAudit(List<Draft> out, List<AuditLog> logs) {
        for (AuditLog log : logs) {
            List<Map<String, Object>> changes = changes(log.getDetailsJson());
            if (AuditAction.ASSIGN.equals(log.getAction())) {
                Map<String, Object> change = changes.stream()
                    .filter(c -> ASSIGNED_USER_FIELD.equals(c.get(FIELD_KEY))).findFirst().orElse(Map.of());
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("from", change.get(OLD_KEY));
                p.put("to", change.get(NEW_KEY));
                out.add(auditDraft("audit:" + log.getId(), TYPE_ASSIGNEE_CHANGED, log, p));
                continue;
            }
            if (AuditAction.CREATE.equals(log.getAction())) {
                continue;   // CREATED — lidning o'zidan
            }
            for (Map<String, Object> change : changes) {
                Object field = change.get(FIELD_KEY);
                if (field == null || NON_FIELD_CHANGES.contains(field.toString())) {
                    continue;
                }
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("field", field.toString());
                // V103: telefon yashirilgan bo'lsa (TARGETOLOG, show-phone=false) — eski/yangi qiymat ham chiqmasin
                boolean maskPhone = field.toString().toLowerCase(java.util.Locale.ROOT).contains("phone")
                    && targetologPolicy.hidePhone();
                p.put("old", maskPhone ? null : change.get(OLD_KEY));
                p.put("new", maskPhone ? null : change.get(NEW_KEY));
                p.put("action", log.getAction());
                out.add(auditDraft("audit:" + log.getId() + ":" + field, TYPE_FIELD_CHANGED, log, p));
            }
        }
    }

    /** Vazifa audit yozuvlaridagi {@code dueAt} o'zgarishi ({@code /postpone} yoki {@code PATCH} tahrir). */
    private void addReschedules(List<Draft> out, List<AuditLog> logs, Map<Long, Task> tasks) {
        for (AuditLog log : logs) {
            if (AuditAction.CREATE.equals(log.getAction())) {
                continue;
            }
            for (Map<String, Object> change : changes(log.getDetailsJson())) {
                if (!DUE_AT_FIELD.equals(change.get(FIELD_KEY))) {
                    continue;
                }
                Task t = tasks.get(log.getEntityId());
                Map<String, Object> p = t != null ? taskBase(t) : new LinkedHashMap<>(Map.of("taskId", log.getEntityId()));
                p.put("from", change.get(OLD_KEY));
                p.put("to", change.get(NEW_KEY));
                out.add(auditDraft("audit:" + log.getId() + ":" + DUE_AT_FIELD, TYPE_TASK_RESCHEDULED, log, p));
            }
        }
    }

    private void addCalls(List<Draft> out, List<PhoneCall> calls) {
        if (calls.isEmpty()) {
            return;
        }
        Map<Long, CallRecording> recordings = new HashMap<>();
        for (CallRecording r : callRecordingRepository.findByCallIdIn(calls.stream().map(PhoneCall::getId).toList())) {
            if (r.getDeletedAt() == null) {
                recordings.put(r.getCallId(), r);
            }
        }
        for (PhoneCall c : calls) {
            CallRecording rec = recordings.get(c.getId());
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("callId", c.getId());
            p.put("direction", c.getDirection() != null ? c.getDirection().name() : null);
            p.put("durationSec", c.getDurationSec());
            p.put("phone", c.getPhoneRaw());
            p.put("resultCode", c.getResultCode() != null ? c.getResultCode().name() : null);
            p.put("note", c.getNote());
            p.put("recordingId", rec != null ? rec.getId() : null);
            p.put("recordingDurationSec", rec != null ? rec.getDurationSec() : null);
            out.add(new Draft("call:" + c.getId(), TYPE_CALL, c.getStartedAt(), c.getUserId(), p));
        }
    }

    private Draft auditDraft(String id, String type, AuditLog log, Map<String, Object> payload) {
        Draft d = new Draft(id, type, log.getCreatedAt(), log.getUserId(), payload);
        d.fallbackName = log.getUsername();
        return d;
    }

    private List<TaskResponse> openTasks(List<Task> tasks) {
        return tasks.stream()
            .filter(t -> t.getStatus() == TaskStatus.OPEN)
            .sorted(Comparator.comparing(Task::getDueAt, Comparator.nullsLast(Comparator.<LocalDateTime>naturalOrder())))
            .map(taskService::toResponse)
            .toList();
    }

    // ── Yordamchilar ────────────────────────────────────────────────────

    /** Ismi yo'q aktyorlar (audit, qo'ng'iroq) — bitta so'rov bilan. */
    private Map<Long, String> resolveNames(List<Draft> page) {
        Set<Long> ids = new HashSet<>();
        for (Draft d : page) {
            if (d.actorId != null && d.actorName == null) {
                ids.add(d.actorId);
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        for (User u : userRepository.findAllById(ids)) {
            names.put(u.getId(), nameOf(u));
        }
        return names;
    }

    @SuppressWarnings(value = "unchecked")
    private List<Map<String, Object>> changes(String detailsJson) {
        if (detailsJson == null || detailsJson.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> payload = objectMapper.readValue(detailsJson, Map.class);
            Object rows = payload.get(CHANGES_KEY);
            if (!(rows instanceof List<?> list)) {
                return List.of();
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object row : list) {
                if (row instanceof Map<?, ?> map) {
                    out.add((Map<String, Object>) map);
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("Lenta: audit detailsJson o'qilmadi: {}", e.getMessage());
            return List.of();
        }
    }

    private JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static Long idOf(User user) {
        return user != null ? user.getId() : null;
    }

    static String nameOf(User user) {
        if (user == null) {
            return null;
        }
        String name = (nz(user.getFirstName()) + " " + nz(user.getLastName())).trim();
        return name.isEmpty() ? user.getUsername() : name;
    }

    private static String nz(String s) {
        return s != null ? s : "";
    }

    /** Saralanadigan oraliq yozuv: aktyor ismi keyinroq (sahifa uchungina) to'ldiriladi. */
    private static final class Draft {
        final String id;
        final String type;
        final LocalDateTime at;
        final Long actorId;
        final Map<String, Object> payload;
        String actorName;
        String fallbackName;

        Draft(String id, String type, LocalDateTime at, Long actorId, Map<String, Object> payload) {
            this.id = id;
            this.type = type;
            this.at = at;
            this.actorId = actorId;
            this.payload = payload;
        }

        LocalDateTime sortAt() {
            return at != null ? at : NO_TIME;
        }

        LeadFeedResponse.Event toEvent(Map<Long, String> names) {
            String name = actorName;
            if (name == null && actorId != null) {
                name = names.getOrDefault(actorId, fallbackName);
            }
            LeadFeedResponse.Actor actor = actorId == null && name == null ? null : new LeadFeedResponse.Actor(actorId, name);
            return new LeadFeedResponse.Event(id, type, at, actor, payload);
        }
    }

    /**
     * Kursor: {@code (at, id)} — {@code nextBefore} sifatida base64url ("at|id"). Oddiy ISO sana/vaqt ham qabul
     * qilinadi ({@code id} siz — shu vaqtdan qat'iy oldingilar).
     */
    record Cursor(LocalDateTime at, String id) {

        static Cursor parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String value = raw.trim();
            try {
                return new Cursor(LocalDateTime.parse(value), null);
            } catch (DateTimeParseException ignored) {
                // keyingi shakl
            }
            try {
                return new Cursor(LocalDate.parse(value).atStartOfDay(), null);
            } catch (DateTimeParseException ignored) {
                // keyingi shakl
            }
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
                int sep = decoded.indexOf('|');
                if (sep > 0 && sep < decoded.length() - 1) {
                    String at = decoded.substring(0, sep);
                    return new Cursor(NO_TIME_TOKEN.equals(at) ? NO_TIME : LocalDateTime.parse(at),
                        decoded.substring(sep + 1));
                }
            } catch (IllegalArgumentException | DateTimeParseException ignored) {
                // pastda 400
            }
            throw new BadRequestException("Noto'g'ri before qiymati: " + raw
                + " (nextBefore yoki ISO sana/vaqt kutiladi)");
        }

        static String encode(Draft d) {
            String at = d.at != null ? d.at.toString() : NO_TIME_TOKEN;
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((at + "|" + d.id).getBytes(StandardCharsets.UTF_8));
        }

        /** Hodisa kursordan KEYIN (ya'ni eskiroq) turadimi — {@link #NEWEST_FIRST} tartibida. */
        boolean isBefore(Draft d) {
            int byTime = d.sortAt().compareTo(at);
            if (byTime != 0) {
                return byTime < 0;
            }
            return id != null && d.id.compareTo(id) < 0;
        }
    }
}
