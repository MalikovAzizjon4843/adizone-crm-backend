package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.config.Messages;
import com.crm.dto.request.LeadAssignRequest;
import com.crm.dto.request.LeadCommentRequest;
import com.crm.dto.request.LeadNoteRequest;
import com.crm.dto.request.LeadConvertRequest;
import com.crm.dto.request.LeadCreateRequest;
import com.crm.dto.request.LeadFilter;
import com.crm.dto.request.LeadRequest;
import com.crm.dto.request.NextTaskRequest;
import com.crm.dto.request.StudentGroupRequest;
import com.crm.dto.response.LeadCommentResponse;
import com.crm.dto.response.LeadNoteResponse;
import com.crm.dto.response.LeadConvertResponse;
import com.crm.dto.response.LeadOperatorResponse;
import com.crm.dto.response.LeadOperatorStatsResponse;
import com.crm.dto.response.LeadResponse;
import com.crm.dto.response.LeadKanbanColumnDto;
import com.crm.dto.response.LeadKanbanStatsResponse;
import com.crm.dto.response.LeadStatsResponse;
import com.crm.dto.response.LeadStatusHistoryResponse;
import com.crm.dto.response.LeadWithoutTaskStatsResponse;
import com.crm.dto.response.PageResponse;
import com.crm.entity.LeadAssignment;
import com.crm.entity.Lead;
import com.crm.entity.LeadComment;
import com.crm.entity.LeadNote;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.LeadStatusHistory;
import com.crm.entity.Student;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.LeadTaskState;
import com.crm.entity.enums.MarketingSource;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.StudentStatus;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import com.crm.exception.ForbiddenException;
import com.crm.exception.DuplicateResourceException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.LeadCommentRepository;
import com.crm.repository.LeadNoteRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStatusHistoryRepository;
import com.crm.notification.NotificationRequest;
import com.crm.notification.NotificationService;
import com.crm.notification.NotificationType;
import com.crm.repository.StudentRepository;
import com.crm.repository.UserRepository;
import com.crm.util.SourceCatalog;
import com.crm.util.UtmUrls;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LeadService {

    private static final String PAYMENT_COMMENT_TEXT = "To'lov qabul qilindi";
    private static final String AMOUNT_CHANGED_TEXT = "To'lov summasi o'zgartirildi";
    private static final String AMOUNT_REMOVED_TEXT = "To'lov summasi olib tashlandi";

    /**
     * "850 000" — probel bilan, o'zbekcha pul yozilishi.
     *
     * <p>Har chaqiruvda yangisi yaratiladi: {@code DecimalFormat} thread-safe
     * emas, umumiy static nusxa parallel so'rovlarda buzilgan matn berardi.
     */
    private static DecimalFormat moneyFormat() {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.ROOT);
        symbols.setGroupingSeparator(' ');
        return new DecimalFormat("#,##0.##", symbols);
    }

    private final LeadRepository leadRepository;
    private final LeadCommentRepository leadCommentRepository;
    private final LeadNoteRepository leadNoteRepository;
    private final LeadStatusHistoryRepository leadStatusHistoryRepository;
    private final StudentRepository studentRepository;
    private final StudentService studentService;
    private final GroupService groupService;
    private final UserRepository userRepository;
    private final TaskService taskService;
    private final LeadSettingsService leadSettingsService;
    private final LeadAccessService leadAccessService;
    private final LeadStageService leadStageService;
    private final Messages messages;
    private final EntityManager entityManager;
    private final com.crm.dashboard.LeadFunnelTracker leadFunnelTracker;
    private final NotificationService notificationService;
    private final LeadRejectReasonService leadRejectReasonService;
    private final LeadFilterSpecBuilder leadFilterSpecBuilder;
    /** V103: TARGETOLOG uchun telefon ko'rinishi ({@code app.roles.targetolog.show-phone}). */
    private final TargetologPolicy targetologPolicy;

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Lead",
        summary = "'Yangi lid: ' + #result.fullName",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse createLead(LeadRequest request) {
        Utm utm = Utm.of(request);
        Lead lead = Lead.builder()
                .fullName(request.getFullName())
                .phone(request.getPhone())
                .parentPhone(request.getParentPhone())
                .address(request.getAddress())
                .course(request.getCourse())
                // Sayt formasi: format berilmasa null ("aniqlanmagan"), OFFLINE taxmin qilinmaydi (16.10.2026)
                .format(request.getFormat() != null && !request.getFormat().isBlank()
                        ? request.getFormat().trim().toUpperCase()
                        : null)
                .source(request.getSource() != null
                        ? request.getSource().toUpperCase()
                        : "WEBSITE")
                .notes(request.getNotes())
                .status(Lead.DEFAULT_STATUS)
                .converted(false)
                .utmSource(utm.source())
                .utmMedium(utm.medium())
                .utmCampaign(utm.campaign())
                .utmContent(utm.content())
                .utmTerm(utm.term())
                .clickId(utm.clickId())
                .landingUrl(utm.landingUrl())
                .referrer(utm.referrer())
                .firstSeenAt(utm.firstSeenAt())
                .build();
        Lead saved = leadRepository.save(lead);
        // Sirsiz log: ism / telefon / to'liq URL (klik ID, shaxsiy parametrlar) yozilmaydi
        log.info("Sayt lidi #{}: utm_source={}, utm_campaign={}, utm_content={}, landing={}, clickId={}",
                saved.getId(), utm.source(), utm.campaign(), utm.content(), UtmUrls.hostOf(utm.landingUrl()),
                utm.clickId() != null ? "bor" : "yo'q");
        // Standart mas'ul (sozlama bo'lsa) va vazifa majburiyligi (V79): ochiq forma bloklanmaydi
        leadSettingsService.assignIfUnassigned(saved, null);
        taskService.createInitialTaskIfRequired(saved, null);
        return toResponse(saved);
    }

    /**
     * Sayt formasining UTM qiymatlari (V101) — tozalangan. Aniq berilmagan UTM / klik ID {@code landingUrl} so'rov
     * qatoridan olinadi; {@code landingUrl} faqat http(s) (aks holda 400 {@code lead.utm.urlInvalid}), yaroqsiz
     * {@code referrer} esa jimgina tashlanadi.
     */
    record Utm(String source, String medium, String campaign, String content, String term, String clickId,
               String landingUrl, String referrer, LocalDateTime firstSeenAt) {

        static Utm of(LeadRequest r) {
            String landing = UtmUrls.httpUrlOrNull(r.getLandingUrl(), "lead.utm.urlInvalid");
            // Referrer brauzerdan keladi (android-app://, about:blank ...) — yaroqsizi lidni yo'qotmasin: tashlanadi
            String referrer;
            try {
                referrer = UtmUrls.httpUrlOrNull(r.getReferrer(), "lead.utm.urlInvalid");
            } catch (com.crm.exception.CodedException e) {
                referrer = null;
            }
            Map<String, String> q = UtmUrls.queryParams(landing);
            int max = LeadRequest.UTM_MAX;
            String clickId = UtmUrls.clean(r.getClickId(), max);
            if (clickId == null) {
                clickId = UtmUrls.clean(r.getFbclid(), max);
            }
            if (clickId == null) {
                clickId = UtmUrls.clean(r.getGclid(), max);
            }
            if (clickId == null) {
                for (String key : UtmUrls.CLICK_ID_KEYS) {
                    clickId = UtmUrls.clean(q.get(key), max);
                    if (clickId != null) {
                        break;
                    }
                }
            }
            return new Utm(
                    firstNonNull(UtmUrls.clean(r.getUtmSource(), max), UtmUrls.clean(q.get("utm_source"), max)),
                    firstNonNull(UtmUrls.clean(r.getUtmMedium(), max), UtmUrls.clean(q.get("utm_medium"), max)),
                    firstNonNull(UtmUrls.clean(r.getUtmCampaign(), max), UtmUrls.clean(q.get("utm_campaign"), max)),
                    firstNonNull(UtmUrls.clean(r.getUtmContent(), max), UtmUrls.clean(q.get("utm_content"), max)),
                    firstNonNull(UtmUrls.clean(r.getUtmTerm(), max), UtmUrls.clean(q.get("utm_term"), max)),
                    clickId, landing, referrer,
                    UtmUrls.parseFirstSeen(r.getFirstSeenAt(), java.time.ZoneId.systemDefault(), LocalDateTime.now(),
                            "lead.utm.firstSeenAtInvalid"));
        }

        private static String firstNonNull(String a, String b) {
            return a != null ? a : b;
        }
    }

    /**
     * Xodim tomonidan lid yaratish — kanbandagi tez qo'shish uchun.
     *
     * <p>{@link #createLead} dan farqi: bosqich va operator berilishi mumkin,
     * {@code createdBy} to'ldiriladi. Ochiq forma oqimi tegilmagan.
     *
     * <p>Telefon dublikati TEKSHIRILMAYDI — {@code /public} da ham
     * tekshirilmaydi va ikkisi bir xil qoidada qolishi kerak. Bu ataylab
     * qoldirilgan bo'shliq: {@code leads.phone} ustunida unique indeks yo'q.
     */
    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Lead",
        summary = "'Yangi lid (qo''lda): ' + #result.fullName",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse createLeadByStaff(LeadCreateRequest request) {
        User current = leadAccessService.getCurrentUserOrThrow();
        Optional<Long> scope = leadAccessService.resolveOperatorScope();
        User assignee = resolveLeadAssignee(request.getAssignedUserId(), current, scope);
        String initialStatus = initialStatus(request);
        // V101: rolga ko'rinmaydigan voronkaga lid yaratib bo'lmaydi
        leadAccessService.assertCanUseStage(initialStatus);
        // Kanbanning "Rad etildi" ustuniga tez qo'shish ham rad etish — sabab majburiy (V95)
        LeadRejectReasonService.Resolved rejection = leadStageService.isRejected(initialStatus)
                ? leadRejectReasonService.resolve(
                        LeadRejectInput.of(request.getRejectReasonId(), request.getRejectComment()), true,
                        leadStageService.pipelineIdOf(initialStatus))
                : null;

        Lead lead = Lead.builder()
                .fullName(request.getFullName())
                .phone(request.getPhone())
                .parentPhone(request.getParentPhone())
                .address(request.getAddress())
                .course(request.getCourse())
                .format(request.getFormat() != null
                        ? request.getFormat().toUpperCase()
                        : "OFFLINE")
                .source(request.getSource() != null
                        ? request.getSource().toUpperCase()
                        : "WEBSITE")
                .notes(request.getNotes())
                .status(initialStatus)
                .rejectReason(rejection != null ? rejection.reason() : null)
                .rejectComment(rejection != null ? rejection.comment() : null)
                .assignedUser(assignee)
                .assignedAt(assignee != null ? leadFunnelTracker.now() : null)
                .createdBy(current)
                .converted(false)
                .build();
        Lead saved = leadRepository.save(lead);
        // Direktor dashboardi: boshlang'ich bosqich sanasi va tayinlash tarixi
        leadFunnelTracker.onCreated(saved, current);
        // Operator tanlanmagan bo'lsa (ADMIN tez qo'shishi) — standart mas'ul; keyin vazifa majburiyligi (V79)
        leadSettingsService.assignIfUnassigned(saved, null);
        taskService.createInitialTaskIfRequired(saved, null);
        return toResponse(saved);
    }

    /**
     * Tez qo'shish bosqichi: {@code status} (faol) yoki {@code pipelineId} voronkasining birinchi bosqichi, ikkalasi
     * ham yo'q — NEW. Ikkalasi berilsa — bosqich shu voronkada bo'lishi shart.
     */
    private String initialStatus(LeadCreateRequest request) {
        Long pipelineId = request.getPipelineId() != null
                ? leadAccessService.requireVisiblePipeline(request.getPipelineId()).id()
                : null;
        if (request.getStatus() != null && !request.getStatus().isBlank()) {
            String code = leadStageService.requireActiveCode(request.getStatus());
            if (pipelineId != null && !pipelineId.equals(leadStageService.pipelineIdOf(code))) {
                throw CodedException.badRequest("lead.pipeline.stageMismatch", code);
            }
            return code;
        }
        if (pipelineId == null) {
            return Lead.DEFAULT_STATUS;
        }
        return leadStageService.firstStageOf(pipelineId)
                .orElseThrow(() -> CodedException.badRequest("leadPipeline.noStages", pipelineId));
    }

    /**
     * "Adizone Qo'ng'iroqlar": notanish raqamdan kiruvchi / javobsiz qo'ng'iroq → avtomatik lid (docs/design/calls.md
     * §4.2). Manba {@link SourceCatalog#PHONE_CALL}, mas'ul va yaratuvchi — qurilma egasi, format aniqlanmagan (null —
     * sayt formasidagi kabi). Kanban tez qo'shishi bilan bir xil yon ta'sirlar: funnel tarixi va vazifa majburiyligi (V79).
     * Telefon bo'yicha dedupe — chaqiruvchida ({@code CallContactMatcher}).
     */
    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Lead",
        summary = "'Yangi lid (qo''ng''iroq): ' + #result.fullName",
        entityId = "#result.id",
        label = "#result.fullName")
    public Lead createFromCall(String fullName, String phone, User owner, String notes) {
        Lead lead = Lead.builder()
                .fullName(fullName)
                .phone(phone)
                .source(SourceCatalog.PHONE_CALL)
                .notes(notes)
                .status(Lead.DEFAULT_STATUS)
                .assignedUser(owner)
                .assignedAt(owner != null ? leadFunnelTracker.now() : null)
                .createdBy(owner)
                .converted(false)
                .build();
        Lead saved = leadRepository.save(lead);
        leadFunnelTracker.onCreated(saved, owner);
        taskService.createInitialTaskIfRequired(saved, owner);
        return saved;
    }

    /**
     * Yangi lid uchun operatorni aniqlaydi.
     *
     * <p>Berilmasa: SALES_MANAGER o'ziga oladi (aks holda o'zi yaratgan lidni
     * darhol yo'qotardi), ADMIN/SUPER_ADMIN da null qoladi va lid
     * "Biriktirilmagan" ustuniga tushadi.
     *
     * <p>Doirali foydalanuvchi boshqa odamga biriktira olmaydi — bu
     * {@code TaskService.resolveAssignee} bilan bir xil qoida.
     */
    private User resolveLeadAssignee(Long requestedId, User current, Optional<Long> scope) {
        if (requestedId == null) {
            return scope.isPresent() ? current : null;
        }
        if (scope.isPresent() && !requestedId.equals(current.getId())) {
            throw new ForbiddenException("Lidni faqat o'zingizga biriktira olasiz");
        }
        User target = userRepository.findById(requestedId)
                .orElseThrow(() -> new ResourceNotFoundException("User", requestedId));
        if (!LeadAccessService.canBeOperator(target.getRole())) {
            throw new BadRequestException(
                "Faqat ADMIN, SUPER_ADMIN, SALES_HEAD yoki SALES_MANAGER operator sifatida biriktiriladi");
        }
        if (!Boolean.TRUE.equals(target.getIsActive())) {
            throw new BadRequestException("Faol bo'lmagan foydalanuvchiga lid biriktirilmaydi");
        }
        return target;
    }

    @Transactional(readOnly = true)
    public PageResponse<LeadResponse> getAll(
            int page, int size, String status, String search,
            Long assignedUserId, Boolean unassigned,
            String fromDate, String toDate, String source) {
        return getAll(page, size, status, search, assignedUserId, unassigned, fromDate, toDate, source, null);
    }

    /**
     * {@code stageIds} — bosqich id lari ({@code ?stageId=3&stageId=5} yoki {@code ?stageId=3,5}); bir nechtasi — YOKI.
     * {@code status} (kodlar) bilan birga berilsa — ikkalasi ham bajarilishi kerak (VA).
     */
    @Transactional(readOnly = true)
    public PageResponse<LeadResponse> getAll(
            int page, int size, String status, String search,
            Long assignedUserId, Boolean unassigned,
            String fromDate, String toDate, String source, List<Long> stageIds) {
        return getAll(page, size,
            LeadFilter.legacy(status, search, assignedUserId, unassigned, fromDate, toDate, source, stageIds));
    }

    /**
     * Lidlar ro'yxati — kengaytirilgan filtr ({@link LeadFilter}, {@link LeadFilterSpecBuilder}) + doira.
     * Doira (LeadScope) so'rovga majburan qo'shiladi; SALES_MANAGER da eski {@code assignedUserId} e'tiborga
     * olinmaydi, {@code unassigned} — faqat sales-see-unassigned yoqilgan bo'lsa.
     */
    @Transactional(readOnly = true)
    public PageResponse<LeadResponse> getAll(int page, int size, LeadFilter filter) {
        LeadScope scope = leadAccessService.currentScope();
        requireVisiblePipeline(filter);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by("createdAt").descending());
        Page<Lead> leads = leadRepository.findAll(leadFilterSpecBuilder.build(filter, scope), pageable);
        return toPageResponse(leads);
    }

    /** Aniq berilgan {@code pipelineId} rolga ko'rinmasa — 404 {@code leadPipeline.notFound} (V101). */
    private void requireVisiblePipeline(LeadFilter filter) {
        if (leadFilterSpecBuilder.pipelineExplicit(filter)) {
            leadFilterSpecBuilder.pipelineOf(filter).ifPresent(leadAccessService::requireVisiblePipeline);
        }
    }

    @Transactional(readOnly = true)
    public LeadResponse getById(Long id) {
        return toResponse(leadAccessService.requireVisibleLead(id));
    }

    /**
     * Lid bosqichlari tarixi — yangidan eskiga.
     *
     * <p>{@code daysInPreviousStatus} shu yerda hisoblanadi: yozuvlar ketma-ket
     * bo'lgani uchun ikki o'tish orasidagi farq oldingi bosqichda o'tirgan
     * vaqtni beradi. Eng eski yozuvda null — lid yaratilgan paytdan
     * birinchi o'tishgacha bo'lgan davr uchun tarix yozuvi yo'q.
     */
    @Transactional(readOnly = true)
    public List<LeadStatusHistoryResponse> getHistory(Long id) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", id));
        leadAccessService.assertCanAccessLead(lead);

        return toHistoryResponses(
            leadStatusHistoryRepository.findByLead_IdOrderByChangedAtDesc(id));
    }

    /**
     * Bosqich tarixini DTO ga o'giradi. Paket ichida ochiq, chunki
     * {@code LeadTimelineService} ham shu mapperni ishlatadi — lenta
     * ruxsatni bir marta o'zi tekshirib, repositoryga to'g'ridan-to'g'ri
     * murojaat qiladi, mapping esa ikki joyda takrorlanmasin.
     *
     * <p>{@code rows} yangidan eskiga saralangan bo'lishi SHART:
     * {@code daysInPreviousStatus} ikki qo'shni yozuv orasidagi farqdan
     * hisoblanadi.
     */
    List<LeadStatusHistoryResponse> toHistoryResponses(List<LeadStatusHistory> rows) {
        List<LeadStatusHistoryResponse> result = new java.util.ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            LeadStatusHistory row = rows.get(i);
            Long days = null;
            if (i + 1 < rows.size()) {
                days = java.time.Duration.between(
                    rows.get(i + 1).getChangedAt(), row.getChangedAt()).toDays();
            }
            result.add(LeadStatusHistoryResponse.builder()
                .id(row.getId())
                .fromStatus(row.getFromStatus())
                .fromStatusLabel(row.getFromStatus() != null
                    ? translateStatus(row.getFromStatus()) : null)
                .toStatus(row.getToStatus())
                .toStatusLabel(translateStatus(row.getToStatus()))
                .changedById(row.getChangedBy() != null ? row.getChangedBy().getId() : null)
                .changedByName(row.getChangedBy() != null
                    ? formatUserName(row.getChangedBy()) : null)
                .changedAt(row.getChangedAt())
                .note(row.getNote())
                .rejectReasonId(row.getRejectReason() != null ? row.getRejectReason().getId() : null)
                .rejectReasonName(row.getRejectReason() != null ? row.getRejectReason().getName() : null)
                .rejectComment(row.getRejectComment())
                .daysInPreviousStatus(days)
                .build());
        }
        return result;
    }

    @Transactional
    @Audited(action = AuditAction.ASSIGN, entity = "Lead",
        summary = "'Lid operatori: ' + (#result.assignedUserName ?: 'biriktirilmagan')",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse assignLead(Long id, LeadAssignRequest request) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", id));
        leadAccessService.assertCanAccessLead(lead);
        String previousOperator = lead.getAssignedUser() != null
                ? formatUserName(lead.getAssignedUser()) : null;
        Long previousAssigneeId = lead.getAssignedUser() != null ? lead.getAssignedUser().getId() : null;

        if (request.getUserId() == null) {
            lead.setAssignedUser(null);
            lead.setAssignedAt(null);
        } else {
            User user = userRepository.findById(request.getUserId())
                    .orElseThrow(() -> new ResourceNotFoundException("User", request.getUserId()));
            // Ro'yxat LeadAccessService.OPERATOR_ROLES bilan bir xil bo'lishi SHART:
            // lid operatori bo'la olgan odam unga vazifa mas'uli ham bo'la olishi kerak.
            if (!LeadAccessService.canBeOperator(user.getRole())) {
                throw new BadRequestException(
                    "Faqat ADMIN, SUPER_ADMIN, SALES_HEAD yoki SALES_MANAGER operator sifatida biriktiriladi");
            }
            lead.setAssignedUser(user);
            lead.setAssignedAt(leadFunnelTracker.now());
        }
        // Direktor dashboardi: tayinlash tarixi (lead_assignments)
        leadFunnelTracker.onAssigned(lead, lead.getAssignedUser(), getCurrentUser(), leadFunnelTracker.now());
        AuditContext.change("assignedUser", previousOperator,
                lead.getAssignedUser() != null ? formatUserName(lead.getAssignedUser()) : null);
        // V80: tizim yaratgan OCHIQ vazifalar yangi mas'ulga o'tadi — shu ASSIGN audit yozuvida
        List<Long> movedTasks = taskService.reassignAutoTasks(lead, lead.getAssignedUser());
        if (!movedTasks.isEmpty()) {
            AuditContext.change("autoTasksReassigned", null, movedTasks);
        }
        User assignee = lead.getAssignedUser();
        if (assignee != null && !request.isSuppressNotification()
                && !assignee.getId().equals(previousAssigneeId)) {
            // Yangi mas'ulga qo'ng'iroqcha; o'zini o'zi biriktirsa — yo'q
            User actor = getCurrentUser();
            notificationService.dispatch(NotificationRequest.builder()
                .type(NotificationType.LEAD_ASSIGNED)
                .staffUserId(assignee.getId())
                .excludeUserId(actor != null ? actor.getId() : null)
                .arg(lead.getFullName())
                .arg(actor != null ? formatUserName(actor) : "tizim")
                .link("/leads?lead=" + lead.getId())
                .entityType("Lead")
                .entityId(lead.getId())
                .build());
        }
        return toResponse(leadRepository.save(lead));
    }

    @Transactional
    @Audited(action = AuditAction.STATUS_CHANGE, entity = "Lead",
        summary = "'Lid bosqichi: ' + #result.status",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse updateStatus(Long id, String status, BigDecimal amount) {
        return updateStatus(id, status, amount, null);
    }

    /**
     * Bosqichni o'zgartiradi; {@code nextTask} berilsa shu tranzaksiyada lidga vazifa yaratiladi.
     *
     * <p>Vazifa majburiyligi (V79): yangi bosqich {@code requires_task} va lidda ochiq vazifa
     * yo'q bo'lsa {@code nextTask} shart — aks holda 400 {@code lead.task.required}. Faqat
     * bosqich HAQIQATAN o'zgarganda: shu bosqichga qayta saqlash (summa tahriri) eski lidni
     * retroaktiv bloklamaydi.
     */
    @Transactional
    @Audited(action = AuditAction.STATUS_CHANGE, entity = "Lead",
        summary = "'Lid bosqichi: ' + #result.status",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse updateStatus(Long id, String status, BigDecimal amount, NextTaskRequest nextTask) {
        return updateStatus(id, status, amount, nextTask, LeadRejectInput.NONE, true);
    }

    /**
     * Bosqichni o'zgartiradi — CRM (karta, kanban drag, ommaviy) va qo'ng'iroqlar ilovasi uchun yagona yo'l.
     *
     * <p>Rad etish (V95): yangi bosqich {@code kind = REJECTED} va lid unga KIRAYOTGAN bo'lsa sabab
     * {@code rejectReasonRequired} da majburiy (CRM — true, qo'ng'iroqlar ilovasi — false: eski ilova versiyalari
     * sababsiz yuboradi). Sabab va izoh lidga hamda {@code lead_status_history} ga yoziladi. Lid REJECTED da
     * turgan bo'lsa va sabab berilsa — tuzatiladi (tarix qatorisiz). REJECTED dan chiqarilganda lid sababi
     * tozalanadi, tarixda qoladi.
     */
    @Transactional
    @Audited(action = AuditAction.STATUS_CHANGE, entity = "Lead",
        summary = "'Lid bosqichi: ' + #result.status",
        entityId = "#result.id",
        label = "#result.fullName")
    public LeadResponse updateStatus(Long id, String status, BigDecimal amount, NextTaskRequest nextTask,
                                     LeadRejectInput reject, boolean rejectReasonRequired) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", id));
        leadAccessService.assertCanAccessLead(lead);

        String newStatus = leadStageService.requireActiveCode(status);
        String oldStatus = lead.getStatus();
        // V101: boshqa voronkaga ko'chirish = shu voronka bosqichiga o'tkazish. Manzil voronkasi rolga ko'rinmasa — 403
        leadAccessService.assertCanUseStage(newStatus);
        Long oldPipeline = leadStageService.pipelineIdOf(oldStatus);
        Long newPipeline = leadStageService.pipelineIdOf(newStatus);

        // Konvert bosqichi — natija, operator qo'yadigan belgi emas. Unga
        // faqat convertToStudent() orqali, o'quvchi haqiqatan yaratilgandan
        // keyin tushiladi. Qo'lda o'tkazilgan lid "o'quvchi" ustunida turardi,
        // students jadvalida esa bo'lmasdi — va convertToStudent o'zining
        // isConverted(status) tekshiruvi tufayli uni rad etib, lidni tuzoqqa
        // tushirardi.
        //
        // Blok faqat KIRISHGA. Konvert bosqichidan chiqish erkin qoladi, aks
        // holda noto'g'ri konvertatsiyani bekor qilib bo'lmasdi. Shu bosqichda
        // turgan lidni o'sha bosqichga qayta saqlash ham bloklanmaydi — bu
        // kirish emas, shuning uchun summani tahrirlash yo'li ochiq qoladi.
        //
        // REJECTED ataylab qamrab olinmagan: rad etish operatorning oddiy
        // amali va hech qanday yon yozuv yaratmaydi.
        if (!newStatus.equals(oldStatus) && leadStageService.isConverted(newStatus)) {
            throw new BadRequestException(messages.get("lead.status.convertedManually"));
        }

        // Rad etish sababi — hech narsa o'zgarmasdan OLDIN tekshiriladi (V95)
        boolean entering = !newStatus.equals(oldStatus);
        boolean toRejected = leadStageService.isRejected(newStatus);
        LeadRejectInput rejectInput = reject != null ? reject : LeadRejectInput.NONE;
        LeadRejectReasonService.Resolved rejection = null;
        if (toRejected && (entering || rejectInput.hasReason())) {
            rejection = leadRejectReasonService.resolve(rejectInput, rejectReasonRequired && entering, newPipeline);
        }

        if (amount != null) {
            if (amount.signum() < 0) {
                throw new BadRequestException(messages.get("lead.amount.negative"));
            }
            AuditContext.change("amount", lead.getAmount(), amount);
            lead.setAmount(amount);
        }

        // Bosqich summa talab qilsa, lidda hech qachon summa bo'lmagan bo'lsa
        // — so'rab olamiz. Avval yozilgan summa yetarli: bir marta to'langan
        // lid keyingi to'lov bosqichida qaytadan so'ralmaydi.
        boolean requiresAmount = leadStageService.requiresAmount(newStatus);
        if (requiresAmount && lead.getAmount() == null) {
            throw new BadRequestException(messages.get("lead.amount.required"));
        }

        if (nextTask == null && !newStatus.equals(oldStatus)
                && taskService.leadNeedsTaskFor(lead, newStatus)) {
            throw CodedException.badRequest("lead.task.required");
        }

        lead.setStatus(newStatus);

        if (rejection != null) {
            applyRejection(lead, rejection);
        } else if (!toRejected) {
            clearRejection(lead);
        }

        // Bir xil bosqichga qayta o'tish tarixni ham, auditni ham to'ldirmasin
        if (!newStatus.equals(oldStatus)) {
            AuditContext.change("status", oldStatus, newStatus);
            if (!java.util.Objects.equals(oldPipeline, newPipeline)) {
                AuditContext.change("pipeline", pipelineCode(oldPipeline), pipelineCode(newPipeline));
                AuditContext.summary("Lid voronkasi: " + pipelineCode(oldPipeline) + " → " + pipelineCode(newPipeline)
                        + " (" + newStatus + ")");
            }
            recordStatusChange(lead, oldStatus, newStatus, null,
                rejection != null ? rejection.reason() : null, rejection != null ? rejection.comment() : null);
            // nextTask (berilgan bo'lsa) pastda — bekor qilishdan KEYIN yaratiladi
            cancelOpenTasksIfClosed(lead, newStatus);
        }

        // Avval bu qoida kodda "ONLINE_PAID"/"OFFLINE_PAID" ro'yxati edi va
        // buyurtmachi yangi to'lov bosqichi qo'shsa unga tushmasdi. Endi
        // bosqichning o'z bayrog'i hal qiladi.
        if (requiresAmount) {
            addSystemComment(lead, paymentCommentText(lead.getAmount()));
        }

        Lead saved = leadRepository.save(lead);
        if (nextTask != null) {
            taskService.createNextTask(saved, nextTask);
        }
        return toResponse(saved);
    }

    private String pipelineCode(Long pipelineId) {
        return leadStageService.pipeline(pipelineId).map(LeadStageService.PipelineView::code)
                .orElse(pipelineId != null ? String.valueOf(pipelineId) : null);
    }

    /** Lidga joriy rad etish sababi va izohini yozadi (audit bilan). */
    private void applyRejection(Lead lead, LeadRejectReasonService.Resolved rejection) {
        String oldName = lead.getRejectReason() != null ? lead.getRejectReason().getName() : null;
        String newName = rejection.reason() != null ? rejection.reason().getName() : null;
        if (!java.util.Objects.equals(oldName, newName)) {
            AuditContext.change("rejectReason", oldName, newName);
        }
        if (!java.util.Objects.equals(lead.getRejectComment(), rejection.comment())) {
            AuditContext.change("rejectComment", lead.getRejectComment(), rejection.comment());
        }
        lead.setRejectReason(rejection.reason());
        lead.setRejectComment(rejection.comment());
    }

    /** REJECTED dan chiqqan lid — joriy sabab tozalanadi (tarixda qoladi). */
    private static void clearRejection(Lead lead) {
        if (lead.getRejectReason() != null || lead.getRejectComment() != null) {
            lead.setRejectReason(null);
            lead.setRejectComment(null);
        }
    }

    /** "To'lov qabul qilindi: 850 000 UZS" — summa bo'sh bo'lsa faqat matn. */
    private static String paymentCommentText(BigDecimal amount) {
        if (amount == null) {
            return PAYMENT_COMMENT_TEXT;
        }
        return PAYMENT_COMMENT_TEXT + ": " + moneyFormat().format(amount) + " UZS";
    }

    /**
     * Summani bosqichdan mustaqil tuzatadi.
     *
     * <p>Kerak edi, chunki {@code updateStatus} summani faqat lidda u
     * BO'LMAGANDA so'raydi: operator 850 000 o'rniga 8 500 000 yozib
     * yuborsa, o'sha oqim orqali tuzatishning iloji yo'q edi.
     *
     * <p>{@code amount = null} — summani olib tashlash. Lekin lid to'lov
     * bosqichida bo'lsa bunga yo'l qo'yilmaydi: aks holda "to'lagan" lid
     * summasiz qolib, kanban yig'indisi bilan ziddiyatga tushardi.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Lead",
        summary = "'Lid summasi o''zgartirildi'",
        entityId = "#id",
        label = "#result.fullName")
    public LeadResponse updateAmount(Long id, BigDecimal amount) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", id));
        leadAccessService.assertCanAccessLead(lead);

        if (amount != null && amount.signum() < 0) {
            throw new BadRequestException(messages.get("lead.amount.negative"));
        }
        if (amount == null && leadStageService.requiresAmount(lead.getStatus())) {
            throw new BadRequestException(messages.get("lead.amount.notRemovable"));
        }

        // compareTo, equals emas: BigDecimal da 850000 va 850000.00 teng emas,
        // lekin bu yerda ular bir xil summa.
        BigDecimal previous = lead.getAmount();
        boolean unchanged = previous == null
                ? amount == null
                : amount != null && previous.compareTo(amount) == 0;
        if (unchanged) {
            // Lentaga ham, auditga ham yozmaymiz: "o'zgartirildi" deb turgan,
            // lekin hech nima o'zgarmagan yozuv jurnalni chalkashtiradi.
            AuditContext.skip();
            return toResponse(lead);
        }

        AuditContext.change("amount", previous, amount);
        lead.setAmount(amount);
        addSystemComment(lead, amountChangeText(previous, amount));

        return toResponse(leadRepository.save(lead));
    }

    /**
     * "To'lov summasi o'zgartirildi: 8 500 000 → 850 000 UZS".
     *
     * <p>Eski qiymat ham ko'rsatiladi: lentada yuqorida "To'lov qabul
     * qilindi: 8 500 000 UZS" yozuvi turadi va faqat yangi sonni yozsak,
     * o'qiyotgan odam qaysi biri to'g'riligini bilmay qolardi.
     */
    private static String amountChangeText(BigDecimal from, BigDecimal to) {
        if (to == null) {
            return AMOUNT_REMOVED_TEXT
                + (from != null ? " (" + moneyFormat().format(from) + " UZS)" : "");
        }
        String formatted = moneyFormat().format(to);
        if (from == null) {
            return AMOUNT_CHANGED_TEXT + ": " + formatted + " UZS";
        }
        return AMOUNT_CHANGED_TEXT + ": "
            + moneyFormat().format(from) + " → " + formatted + " UZS";
    }

    @Transactional
    @Audited(action = AuditAction.COMMENT, entity = "Lead",
        summary = "'Lidga izoh yozildi'",
        entityId = "#leadId")
    public LeadCommentResponse addComment(Long leadId, LeadCommentRequest request) {
        Lead lead = leadRepository.findById(leadId)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", leadId));
        leadAccessService.assertCanAccessLead(lead);
        AuditContext.label(lead.getFullName());
        User author = getCurrentUser();
        if (author == null) {
            throw new BadRequestException("Foydalanuvchi aniqlanmadi");
        }

        LeadComment comment = LeadComment.builder()
                .lead(lead)
                .author(author)
                .text(request.getText().trim())
                .statusAtComment(lead.getStatus())
                .build();
        LeadComment saved = leadCommentRepository.save(comment);
        // Direktor dashboardi: izoh ham operatorning javobi (§1.7)
        leadFunnelTracker.onOperatorAction(lead.getId(), author, LeadAssignment.KIND_COMMENT, leadFunnelTracker.now());
        return toCommentResponse(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<LeadCommentResponse> getComments(Long leadId, int page, int size) {
        if (!leadRepository.existsById(leadId)) {
            throw new ResourceNotFoundException("Lead", leadId);
        }
        leadAccessService.assertCanAccessLead(leadId);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by("createdAt").descending());
        Page<LeadComment> comments = leadCommentRepository.findByLeadIdOrderByCreatedAtDesc(leadId, pageable);
        return PageResponse.<LeadCommentResponse>builder()
                .content(comments.getContent().stream()
                        .map(this::toCommentResponse)
                        .collect(Collectors.toList()))
                .pageNumber(comments.getNumber())
                .pageSize(comments.getSize())
                .totalElements(comments.getTotalElements())
                .totalPages(comments.getTotalPages())
                .last(comments.isLast())
                .build();
    }

    /**
     * Operator tanlash ro'yxati. Manba {@code assignLead} qabul qiladigan
     * ro'yxat bilan bitta — aks holda ro'yxatdan tanlangan odam 400 qaytarardi.
     */
    // ── Lenta izohlari (LeadNote) ───────────────────────────────────

    @Transactional
    public LeadNoteResponse addNote(Long leadId, LeadNoteRequest request) {
        Lead lead = leadRepository.findById(leadId)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", leadId));
        leadAccessService.assertCanAccessLead(lead);

        LeadNote note = LeadNote.builder()
                .lead(lead)
                .text(request.getText().trim())
                .createdBy(leadAccessService.getCurrentUserOrThrow())
                .build();
        return toNoteResponse(leadNoteRepository.save(note));
    }

    @Transactional(readOnly = true)
    public List<LeadNoteResponse> getNotes(Long leadId) {
        leadAccessService.assertCanAccessLead(leadId);
        return toNoteResponses(leadNoteRepository.findByLead_IdOrderByCreatedAtDesc(leadId));
    }

    /**
     * Izohlarni DTO ga o'giradi. {@link #toHistoryResponses} bilan bir xil
     * sabab: lenta ruxsatni o'zi tekshiradi va repositoryga to'g'ridan-to'g'ri
     * boradi, lekin mapping bitta joyda qoladi.
     */
    List<LeadNoteResponse> toNoteResponses(List<LeadNote> notes) {
        return notes.stream()
                .map(this::toNoteResponse)
                .collect(Collectors.toList());
    }

    /** Izohni faqat muallif tahrirlaydi — admin ham boshqaning matnini o'zgartirmaydi. */
    @Transactional
    public LeadNoteResponse updateNote(Long id, LeadNoteRequest request) {
        LeadNote note = loadNoteOrThrow(id);
        User current = leadAccessService.getCurrentUserOrThrow();
        if (!isNoteAuthor(note, current)) {
            throw new ForbiddenException("Izohni faqat muallif tahrirlaydi");
        }
        note.setText(request.getText().trim());
        return toNoteResponse(leadNoteRepository.save(note));
    }

    /** O'chirish — muallif yoki SUPER_ADMIN/ADMIN (SALES_HEAD — faqat o'zinikini). */
    @Transactional
    public void deleteNote(Long id) {
        LeadNote note = loadNoteOrThrow(id);
        if (!leadAccessService.canDeleteOthers()
                && !isNoteAuthor(note, leadAccessService.getCurrentUserOrThrow())) {
            throw new ForbiddenException("Izohni o'chirishga ruxsat yo'q");
        }
        leadNoteRepository.delete(note);
    }

    private LeadNote loadNoteOrThrow(Long id) {
        LeadNote note = leadNoteRepository.findWithLeadById(id)
                .orElseThrow(() -> new ResourceNotFoundException("LeadNote", id));
        leadAccessService.assertCanAccessLead(note.getLead());
        return note;
    }

    private boolean isNoteAuthor(LeadNote note, User user) {
        return note.getCreatedBy() != null
                && user != null
                && user.getId().equals(note.getCreatedBy().getId());
    }

    private LeadNoteResponse toNoteResponse(LeadNote note) {
        return LeadNoteResponse.builder()
                .id(note.getId())
                .uuid(note.getUuid())
                .leadId(note.getLead() != null ? note.getLead().getId() : null)
                .text(note.getText())
                .createdById(note.getCreatedBy() != null ? note.getCreatedBy().getId() : null)
                .createdByName(note.getCreatedBy() != null
                        ? formatUserName(note.getCreatedBy()) : null)
                .createdAt(note.getCreatedAt())
                .updatedAt(note.getUpdatedAt())
                .build();
    }

    @Transactional(readOnly = true)
    public List<LeadOperatorResponse> getOperators() {
        return userRepository.findByRoleInAndIsActiveTrueOrderByFirstNameAscLastNameAsc(
                        LeadAccessService.operatorRoles())
                .stream()
                .map(user -> LeadOperatorResponse.builder()
                        .id(user.getId())
                        .fullName(formatUserName(user))
                        .build())
                .collect(Collectors.toList());
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Student",
        summary = "'Lead o''quvchiga aylantirildi'",
        entityId = "#result.id")
    public LeadConvertResponse convertToStudent(Long id, LeadConvertRequest request) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", id));
        leadAccessService.assertCanAccessLead(lead);

        if (Boolean.TRUE.equals(lead.getConverted())
                || leadStageService.isConverted(lead.getStatus())
                || lead.getStudent() != null) {
            throw new BadRequestException("Bu lid allaqachon o'quvchiga aylantirilgan");
        }
        // V101: o'quvchiga faqat sotuv voronkasidagi lid aylanadi (HR nomzodi — o'quvchi emas)
        if (!leadStageService.countsInSales(lead.getStatus())) {
            throw CodedException.badRequest("lead.pipeline.convertNotAllowed");
        }

        LeadConvertRequest body = request != null ? request : new LeadConvertRequest();

        if (studentRepository.findByPhone(lead.getPhone()).isPresent()) {
            throw new DuplicateResourceException(
                "Student with phone already exists: " + lead.getPhone());
        }

        String fullName = lead.getFullName() != null ? lead.getFullName().trim() : "";
        String firstName = fullName.isEmpty() ? "" : fullName.split("\\s+")[0];
        String lastName = fullName.contains(" ")
            ? fullName.substring(fullName.indexOf(' ') + 1).trim() : "";

        Student student = Student.builder()
                .firstName(firstName)
                .lastName(lastName.isBlank() ? "-" : lastName)
                .phone(lead.getPhone())
                .address(lead.getAddress())
                .notes(lead.getNotes())
                .status(StudentStatus.ACTIVE)
                .admissionDate(LocalDate.now())
                .admissionNumber(studentService.generateNextAdmissionNumber())
                .convertedFromLeadId(lead.getId())
                .marketingSource(parseMarketingSource(lead.getSource()))
                // V79: lid manbasi AYNAN ko'chiriladi (WEBSITE va boshqa xom qiymatlar ham)
                .source(SourceCatalog.fromLead(lead.getSource()))
                .paymentStatus(PaymentStatus.PENDING)
                .build();
        student = studentRepository.save(student);

        User converter = getCurrentUser();
        User attributed = lead.getAssignedUser() != null ? lead.getAssignedUser() : converter;
        if (converter != null) {
            student.setCreatedBy(converter);
        }
        if (attributed != null) {
            student.setAttributedUserId(attributed.getId());
        } else if (converter != null) {
            student.setAttributedUserId(converter.getId());
        }
        student = studentRepository.save(student);

        studentService.syncParentFromPhone(student, lead.getParentPhone(), lead.getAddress());

        if (body.getGroupId() != null) {
            StudentGroupRequest groupRequest = new StudentGroupRequest();
            groupRequest.setStudentId(student.getId());
            groupRequest.setGroupId(body.getGroupId());
            LocalDate joinDate = LocalDate.now();
            groupRequest.setJoinDate(joinDate);
            // R5 (billing-v2 §14.5): standart langar — qo'shilgan sana
            groupRequest.setPaymentStartDate(
                body.getPaymentStartDate() != null ? body.getPaymentStartDate() : joinDate);
            groupRequest.setMonthlyFee(body.getMonthlyFee());
            groupRequest.setPaymentType(body.getPaymentType());
            groupRequest.setLessonPrice(body.getLessonPrice());
            groupRequest.setIsTrial(body.getIsTrial());
            groupRequest.setStudyFormat(body.getStudyFormat());
            groupService.addStudentToGroup(groupRequest);
        }

        Long studentId = student.getId();
        student = studentRepository.findById(studentId)
            .orElseThrow(() -> new ResourceNotFoundException("Student", studentId));

        String convertedCode = leadStageService.convertedCodeFor(body.getStudyFormat());
        String statusBeforeConvert = lead.getStatus();
        // Status ATAYLAB to'g'ridan-to'g'ri yoziladi, updateStatus orqali emas:
        // u endi konvert bosqichiga o'tishni bloklaydi va bu yagona qonuniy
        // yo'l. Bu yerni updateStatus chaqiruviga almashtirmang — konvertatsiya
        // o'z blokiga urilib qoladi.
        lead.setStudent(student);
        lead.setConverted(true);
        lead.setStatus(convertedCode);
        // Rad etilgan liddan o'quvchi — joriy sabab tozalanadi (tarixda qoladi, V95)
        clearRejection(lead);

        if (!convertedCode.equals(statusBeforeConvert)) {
            recordStatusChange(lead, statusBeforeConvert, convertedCode,
                "O'quvchiga aylantirildi");
            cancelOpenTasksIfClosed(lead, convertedCode);
        }
        leadRepository.save(lead);

        return LeadConvertResponse.builder()
            .id(student.getId())
            .admissionNumber(student.getAdmissionNumber())
            .paymentStatus(student.getPaymentStatus())
            .nextPaymentDate(student.getNextPaymentDate())
            .leadId(lead.getId())
            .build();
    }

    /**
     * Kanban sarlavhalari uchun hisoblagichlar — bitta GROUP BY so'rov.
     *
     * <p>Bosqichlar avval nol bilan to'ldiriladi, keyin so'rov natijasi
     * ustiga yoziladi: bo'sh ustun ham javobda qoladi va ro'yxat enum
     * tartibida, ya'ni kanban ustunlari tartibida keladi.
     *
     * <p>SALES_MANAGER uchun doira {@code LeadAccessService} dan olinadi —
     * u faqat o'ziga biriktirilgan lidlarni sanaydi va unda
     * "biriktirilmagan" ustuni tabiiy ravishda nol bo'ladi.
     *
     * <p>{@code totalAmount} — ustundagi lidlar summasining yig'indisi.
     * Summasi yo'q lid nol deb sanaladi, ya'ni bo'sh ustun ham null emas,
     * nol qaytaradi.
     *
     * <p>Filtrlar ({@code search, assignedUserId, unassigned, fromDate, toDate, source}) —
     * {@link #getAll} bilan bir xil spetsifikatsiya ({@link LeadFilterSpecBuilder}) va bir xil
     * SALES_MANAGER qoidasi. Filtr berilmasa — avvalgi so'rovlar (natija o'zgarmaydi).
     */
    @Transactional(readOnly = true)
    public LeadKanbanStatsResponse getKanbanStats(
            String search, Long assignedUserId, Boolean unassigned,
            String fromDate, String toDate, String source) {
        return getKanbanStats(LeadFilter.legacy(null, search, assignedUserId, unassigned, fromDate, toDate, source,
            null));
    }

    /**
     * Kanban sarlavhalari — {@link #getAll(int, int, LeadFilter)} bilan BIR XIL filtr va doira. Bosqich cheklovi
     * ({@code stages}, {@code stageId}, {@code categories}) berilsa faqat shu ustunlar qaytadi.
     */
    @Transactional(readOnly = true)
    public LeadKanbanStatsResponse getKanbanStats(LeadFilter filter) {
        LeadScope scope = leadAccessService.currentScope();
        LeadFilter f = filter != null ? filter : new LeadFilter();
        requireVisiblePipeline(f);
        Specification<Lead> spec = leadFilterSpecBuilder.build(f, scope);
        java.util.Optional<Set<String>> onlyStages = leadFilterSpecBuilder.stageRestriction(f);
        // V101: ustunlar — faqat tanlangan (standart: default) voronka bosqichlari
        java.util.Optional<Long> pipeline = leadFilterSpecBuilder.pipelineOf(f);
        java.util.function.Predicate<String> inPipeline = code -> pipeline.isEmpty()
            || pipeline.get().equals(leadStageService.pipelineIdOf(code));
        // V103: doskadan yashirilgan bosqich (show_on_board = false) — ustun ham, uning lidlari ham (unassigned
        // hisobida ham) kanbanga kirmaydi. Ro'yxat / filtr / karta — o'zgarmaydi (GET /api/leads).
        java.util.function.Predicate<String> onBoard = leadStageService::showsOnBoard;

        List<Object[]> rows;
        if (isUnfiltered(f) && !scope.isRestricted() && !scope.hidesPipelines()) {
            // Tez yo'l: bitta GROUP BY, voronka — qatorlar bo'yicha (status → voronka keshdan)
            rows = leadRepository.countKanbanGrouped().stream()
                .filter(row -> row[0] == null || inPipeline.test(row[0].toString()))
                .toList();
        } else {
            rows = countKanbanGrouped(spec);
        }
        rows = rows.stream().filter(row -> row[0] == null || onBoard.test(row[0].toString())).toList();

        // Bosqichlar tartibi lead_stages dan — bo'sh ustun ham qaytadi (cheklov bo'lsa — faqat cheklovdagilar).
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, BigDecimal> amounts = new LinkedHashMap<>();
        leadStageService.orderedCodes().stream()
            .filter(inPipeline)
            .filter(onBoard)
            .filter(code -> scope.permitsStatus(code))
            .filter(code -> onlyStages.isEmpty() || onlyStages.get().contains(code))
            .forEach(code -> {
                counts.put(code, 0L);
                amounts.put(code, BigDecimal.ZERO);
            });

        long unassignedCount = 0L;
        BigDecimal unassignedAmount = BigDecimal.ZERO;
        for (Object[] row : rows) {
            String code = row[0] != null ? row[0].toString() : null;
            if (code != null) {
                // merge emas: o'chirilgan bosqichdagi eski lid ustun
                // yaratmasin, lekin yo'qolib ham ketmasin
                counts.merge(code, toCount(row[1]), Long::sum);
                amounts.merge(code, toAmount(row[3]), BigDecimal::add);
            }
            unassignedCount += toCount(row[2]);
            unassignedAmount = unassignedAmount.add(toAmount(row[4]));
        }

        List<LeadKanbanColumnDto> columns = new java.util.ArrayList<>(counts.size());
        counts.forEach((code, count) -> columns.add(LeadKanbanColumnDto.builder()
                .status(code)
                .statusLabel(leadStageService.label(code))
                .category(leadStageService.categoryOf(code))
                .count(count)
                .totalAmount(amounts.getOrDefault(code, BigDecimal.ZERO))
                .build()));

        return LeadKanbanStatsResponse.builder()
                .pipelineId(pipeline.orElse(null))
                .columns(columns)
                .unassigned(LeadKanbanColumnDto.builder()
                        .count(unassignedCount)
                        .totalAmount(unassignedAmount)
                        .build())
                .build();
    }

    /** Filtr umuman berilmagan (voronkadan tashqari) — kanban tez yo'l (JPQL guruhlash) ishlatiladi. */
    private static boolean isUnfiltered(LeadFilter f) {
        LeadFilter empty = new LeadFilter();
        empty.setPipelineId(f.getPipelineId());
        return f.equals(empty);
    }

    private static long toCount(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    /** SUM() dialektga qarab BigDecimal, Long yoki Double qaytarishi mumkin. */
    private static BigDecimal toAmount(Object value) {
        if (value instanceof BigDecimal b) {
            return b;
        }
        if (value instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        return BigDecimal.ZERO;
    }

    /**
     * {@link LeadRepository#countKanbanGrouped} ning filtrli varianti: ustunlar shakli bir xil —
     * {@code [status, count, unassignedCount, amountSum, unassignedAmountSum]}.
     *
     * <p>DIQQAT: SUM ichida COALESCE YO'Q (JPQL variantidagi {@code SUM(COALESCE(amount, 0))}
     * o'rniga {@code COALESCE(SUM(amount), 0)}). Hibernate 6 Criteria'da
     * {@code cb.sum(cb.coalesce(path, ...))} ClassCastException beradi
     * ({@code SqmBasicValuedSimplePath → ReturnableType}) — filtrli kanban 500 bergan edi;
     * {@link PaymentService} dagi izohga qarang. Natija bir xil: SQL SUM NULL larni tashlab
     * ketadi, hammasi NULL bo'lsa tashqi COALESCE 0 qaytaradi.
     */
    private List<Object[]> countKanbanGrouped(Specification<Lead> spec) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Lead> root = cq.from(Lead.class);

        Expression<BigDecimal> amount = root.get("amount");
        Predicate isUnassigned = cb.isNull(root.get("assignedUser"));
        Expression<Integer> unassignedOne = cb.<Integer>selectCase().when(isUnassigned, 1).otherwise(0);
        Expression<BigDecimal> unassignedAmount = cb.<BigDecimal>selectCase()
                .when(isUnassigned, amount)
                .otherwise(BigDecimal.ZERO);

        cq.multiselect(
                root.get("status"),
                cb.count(root),
                cb.sum(unassignedOne),
                cb.coalesce(cb.sum(amount), BigDecimal.ZERO),
                cb.coalesce(cb.sum(unassignedAmount), BigDecimal.ZERO));
        Predicate where = spec.toPredicate(root, cq, cb);
        if (where != null) {
            cq.where(where);
        }
        cq.groupBy(root.get("status"));
        return entityManager.createQuery(cq).getResultList();
    }

    @Transactional(readOnly = true)
    public LeadStatsResponse getStats() {
        return getStats(null);
    }

    /**
     * {@code /api/leads/stats} — V101: tanlangan voronka bo'yicha (standart — default; {@code all} — hammasi).
     * Voronka filtri {@link LeadFilterSpecBuilder#pipelineSpec} bilan bir xil.
     */
    @Transactional(readOnly = true)
    public LeadStatsResponse getStats(String pipelineId) {
        LeadFilter pf = new LeadFilter();
        pf.setPipelineId(pipelineId);
        java.util.Optional<Long> pipeline = leadFilterSpecBuilder.pipelineOf(pf);
        if (leadFilterSpecBuilder.pipelineExplicit(pf)) {
            pipeline.ifPresent(leadAccessService::requireVisiblePipeline);
        }
        Specification<Lead> ps = pipeline.map(leadFilterSpecBuilder::pipelineSpec)
            .orElse((root, query, cb) -> cb.conjunction());
        java.util.function.Predicate<String> inPipeline = code -> pipeline.isEmpty()
            || pipeline.get().equals(leadStageService.pipelineIdOf(code));

        Set<String> convertedCodes = leadStageService.convertedCodes();
        Long rejectedPipeline = pipeline.orElse(leadStageService.defaultPipelineId());
        String rejectedCode = leadStageService.rejectedCodes().stream()
            .filter(c -> java.util.Objects.equals(leadStageService.pipelineIdOf(c), rejectedPipeline))
            .findFirst().orElse(null);

        Map<String, Long> byStatus = new LinkedHashMap<>();
        leadStageService.orderedCodes().stream().filter(inPipeline).forEach(code -> byStatus.put(code, 0L));
        leadRepository.countByStatusGrouped().stream()
            .filter(row -> row[0] == null || inPipeline.test(row[0].toString()))
            .forEach(row -> {
            String code = row[0] != null ? row[0].toString() : null;
            if (code == null) {
                return;
            }
            long count = row[1] instanceof Number n ? n.longValue() : 0L;
            byStatus.merge(code, count, Long::sum);
        });

        long convertedByStatus = leadRepository.count(ps.and(
            (root, query, cb) -> root.get("status").in(convertedCodes)));
        long convertedByFlag = leadRepository.count(ps.and(
            (root, query, cb) -> cb.isTrue(root.get("converted"))));
        // Yagona manba: status=CONVERTED (convert oqimi ikkalasini ham yozadi)
        long converted = convertedByStatus;
        // Yagona manba sifatida birinchi konvert bosqichiga yozamiz —
        // byStatus dagi qolgan konvert bosqichlari o'z sonini saqlaydi.
        convertedCodes.stream().findFirst().ifPresent(code -> byStatus.put(code, converted));

        long newCount = byStatus.getOrDefault(Lead.DEFAULT_STATUS, 0L);
        long rejected = rejectedCode != null ? byStatus.getOrDefault(rejectedCode, 0L) : 0L;
        long total = leadRepository.count(ps);

        log.info("Lead stats: CONVERTED(status)={}, converted(flag)={}, NEW={}, REJECTED={}, total={}",
            convertedByStatus, convertedByFlag, newCount, rejected, total);
        if (convertedByStatus != convertedByFlag) {
            log.warn("Lead converted mismatch: status={} vs flag={} — convert oqimi ikkalasini sync qilishi kerak",
                convertedByStatus, convertedByFlag);
        }

        List<LeadOperatorStatsResponse> byOperator =
                countByOperatorGrouped(ps, convertedCodes).stream()
                .map(row -> LeadOperatorStatsResponse.builder()
                        .userId((Long) row[0])
                        .name(row[1] != null ? row[1].toString().trim() : "")
                        .count((Long) row[2])
                        .converted(row[3] != null ? ((Number) row[3]).longValue() : 0L)
                        .build())
                .collect(Collectors.toList());

        return LeadStatsResponse.builder()
                .total(total)
                .newCount(newCount)
                .converted(converted)
                .rejected(rejected)
                .byStatus(byStatus)
                .byOperator(byOperator)
                .unassigned(leadRepository.count(ps.and((root, query, cb) -> cb.isNull(root.get("assignedUser")))))
                .build();
    }

    /**
     * {@link LeadRepository#countByOperatorGrouped} ning voronka filtrli varianti — shakl bir xil:
     * {@code [userId, "Ism Familiya", count, converted]}, soni bo'yicha kamayish.
     */
    private List<Object[]> countByOperatorGrouped(Specification<Lead> spec, Set<String> convertedCodes) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Lead> root = cq.from(Lead.class);
        var user = root.join("assignedUser");
        Expression<Integer> convertedOne = convertedCodes.isEmpty()
            ? cb.literal(0)
            : cb.<Integer>selectCase().when(root.get("status").in(convertedCodes), 1).otherwise(0);
        cq.multiselect(user.get("id"),
                cb.concat(cb.concat(user.<String>get("firstName"), " "), user.<String>get("lastName")),
                cb.count(root), cb.sum(convertedOne));
        Predicate where = spec.toPredicate(root, cq, cb);
        if (where != null) {
            cq.where(where);
        }
        cq.groupBy(user.get("id"), user.get("firstName"), user.get("lastName"));
        cq.orderBy(cb.desc(cb.count(root)));
        return entityManager.createQuery(cq).getResultList();
    }

    /**
     * Vazifasiz lidlar (amoCRM "Без задач"): yopilmagan bosqichda, birorta ham ochiq vazifasi
     * yo'q. {@code TaskService.getStats().noTask} bilan bir xil ta'rif, bu yerda bosqich
     * bo'yicha va ro'yxat bilan.
     *
     * <p>SALES_MANAGER — faqat o'z lidlari ({@code LeadAccessService}). {@code status} faqat
     * ro'yxatni toraytiradi, {@code byStage} ga ta'sir qilmaydi; {@code requiredOnly = true} —
     * faqat {@code requires_task} bosqichlar (qoida buzilganlar).
     */
    @Transactional(readOnly = true)
    public LeadWithoutTaskStatsResponse getWithoutTaskStats(
            String status, Boolean requiredOnly, int page, int size) {
        return getWithoutTaskStats(status, requiredOnly, page, size, null);
    }

    /** V101: {@code pipelineId} — standart default voronka, {@code all} — hammasi. */
    @Transactional(readOnly = true)
    public LeadWithoutTaskStatsResponse getWithoutTaskStats(
            String status, Boolean requiredOnly, int page, int size, String pipelineId) {
        Set<String> requiredCodes = leadStageService.requiredTaskCodes();
        boolean onlyRequired = Boolean.TRUE.equals(requiredOnly);
        LeadFilter pf = new LeadFilter();
        pf.setPipelineId(pipelineId);
        requireVisiblePipeline(pf);
        java.util.Optional<Long> pipeline = leadFilterSpecBuilder.pipelineOf(pf);
        LeadScope scope = leadAccessService.currentScope();

        Specification<Lead> base = withoutOpenTaskSpec(leadStageService.closedCodes())
            .and(scope.toSpec());
        if (pipeline.isPresent()) {
            base = base.and(leadFilterSpecBuilder.pipelineSpec(pipeline.get()));
        }
        if (onlyRequired) {
            base = base.and((root, query, cb) -> requiredCodes.isEmpty()
                ? cb.disjunction()
                : root.get("status").in(requiredCodes));
        }

        Map<String, Long> counts = new LinkedHashMap<>();
        leadStageService.orderedOpenCodes().stream()
            .filter(code -> !leadStageService.isClosed(code) && scope.permitsStatus(code))
            .filter(code -> pipeline.isEmpty() || pipeline.get().equals(leadStageService.pipelineIdOf(code)))
            .filter(code -> !onlyRequired || requiredCodes.contains(code))
            .forEach(code -> counts.put(code, 0L));
        for (Object[] row : countGroupedByStatus(base)) {
            if (row[0] != null) {
                counts.merge(row[0].toString(), toCount(row[1]), Long::sum);
            }
        }
        List<LeadWithoutTaskStatsResponse.StageCount> byStage = new java.util.ArrayList<>(counts.size());
        long total = 0;
        long requiredTotal = 0;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            boolean required = requiredCodes.contains(e.getKey());
            byStage.add(LeadWithoutTaskStatsResponse.StageCount.builder()
                .status(e.getKey())
                .statusLabel(leadStageService.label(e.getKey()))
                .requiresTask(required)
                .count(e.getValue())
                .build());
            total += e.getValue();
            if (required) {
                requiredTotal += e.getValue();
            }
        }

        Specification<Lead> listSpec = base;
        if (status != null && !status.isBlank()) {
            String code = status.trim().toUpperCase(Locale.ROOT);
            listSpec = listSpec.and((root, query, cb) -> cb.equal(root.get("status"), code));
        }
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
            Sort.by("createdAt").descending());

        return LeadWithoutTaskStatsResponse.builder()
            .total(total)
            .requiredTotal(requiredTotal)
            .byStage(byStage)
            .leads(toPageResponse(leadRepository.findAll(listSpec, pageable)))
            .build();
    }

    /** Yopilmagan bosqichda va OCHIQ vazifasi yo'q lidlar ({@code LeadRepository.countOpenLeadsWithoutTask} bilan bir xil). */
    private static Specification<Lead> withoutOpenTaskSpec(Set<String> closedCodes) {
        return (root, query, cb) -> {
            jakarta.persistence.criteria.Subquery<Long> open = query.subquery(Long.class);
            Root<Task> t = open.from(Task.class);
            open.select(t.get("id")).where(
                cb.equal(t.get("lead"), root),
                cb.equal(t.get("status"), com.crm.entity.enums.TaskStatus.OPEN));
            Predicate noOpenTask = cb.not(cb.exists(open));
            return closedCodes.isEmpty()
                ? noOpenTask
                : cb.and(cb.not(root.get("status").in(closedCodes)), noOpenTask);
        };
    }

    private List<Object[]> countGroupedByStatus(Specification<Lead> spec) {
        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Lead> root = cq.from(Lead.class);
        cq.multiselect(root.get("status"), cb.count(root));
        Predicate where = spec.toPredicate(root, cq, cb);
        if (where != null) {
            cq.where(where);
        }
        cq.groupBy(root.get("status"));
        return entityManager.createQuery(cq).getResultList();
    }

    /**
     * Eski status nomlarini tirik qiymatlarga ko'chiradi
     * ({@code POST /api/admin/repair/lead-statuses}).
     *
     * <p>DIQQAT: faqat {@code leads} jadvalini o'zgartiradi.
     * {@code lead_comments.status_at_comment} va
     * {@code lead_status_history} ustunlari bu yerda qamralmaydi —
     * ular uchun {@code db/migration/V44__lead_status_contacted.sql}.
     */
    @Transactional
    public Map<String, Object> migrateLeadStatuses() {
        Map<String, Integer> migrated = new LinkedHashMap<>();
        migrated.put("DAY_1_WORKED", leadRepository.migrateStatus("DAY_1_WORKED", "CONTACTED"));
        migrated.put("DAY_2_WORKED", leadRepository.migrateStatus("DAY_2_WORKED", "CONTACTED"));
        migrated.put("DAY_3_WORKED", leadRepository.migrateStatus("DAY_3_WORKED", "CONTACTED"));
        migrated.put("DAY_4_WORKED", leadRepository.migrateStatus("DAY_4_WORKED", "CONTACTED"));
        migrated.put("IN_PROGRESS", leadRepository.migrateStatus("IN_PROGRESS", "CONTACTED"));
        migrated.put("INTERESTED", leadRepository.migrateStatus("INTERESTED", "CONTACTED"));
        migrated.put("ENROLLED_CONVERTED", leadRepository.migrateEnrolledConverted());
        migrated.put("ENROLLED_ONLINE", leadRepository.migrateEnrolledOnline());
        migrated.put("ENROLLED_OFFLINE", leadRepository.migrateEnrolledOffline());

        Map<String, Object> result = new HashMap<>();
        result.put("migrated", migrated);
        result.put("totalUpdated", migrated.values().stream().mapToInt(Integer::intValue).sum());
        return result;
    }

    /**
     * Bosqich o'tishini tarixga yozadi. Muallif aniqlanmasa ham yozuv
     * yaratiladi — {@code changedBy} null bo'ladi (masalan kelajakdagi
     * avtomatik o'tishlar uchun), chunki o'tish fakti muallifdan muhimroq.
     */
    private void recordStatusChange(Lead lead, String from, String to, String note) {
        recordStatusChange(lead, from, to, note, null, null);
    }

    private void recordStatusChange(Lead lead, String from, String to, String note,
                                    LeadRejectReason rejectReason, String rejectComment) {
        User actor = getCurrentUser();
        LocalDateTime at = leadFunnelTracker.now();
        leadStatusHistoryRepository.save(LeadStatusHistory.builder()
                .lead(lead)
                .fromStatus(from)
                .toStatus(to)
                .changedBy(actor)
                .changedAt(at)
                .note(note)
                .rejectReason(rejectReason)
                .rejectComment(rejectComment)
                .build());
        // Direktor dashboardi: voronka qadami sanalari va operatorning birinchi javobi
        leadFunnelTracker.onStageEntered(lead, to, at);
        leadFunnelTracker.onOperatorAction(lead.getId(), actor, LeadAssignment.KIND_STATUS, at);
    }

    /**
     * Yopiq bosqichga (kind REJECTED/CONVERTED) kirish — lidning ochiq vazifalari bekor qilinadi
     * ({@link TaskService#cancelOpenTasksOfClosedLead}); id lar shu bosqich o'zgarishi audit
     * yozuviga {@code tasksCancelled} sifatida tushadi. Qaytarishda vazifalar tiklanmaydi.
     */
    private void cancelOpenTasksIfClosed(Lead lead, String newStatus) {
        if (!leadStageService.isClosed(newStatus)) {
            return;
        }
        List<Long> cancelled = taskService.cancelOpenTasksOfClosedLead(lead, getCurrentUser());
        if (!cancelled.isEmpty()) {
            AuditContext.change("tasksCancelled", null, cancelled);
        }
    }

    private void addSystemComment(Lead lead, String text) {
        User author = getCurrentUser();
        if (author == null) {
            return;
        }
        LeadComment comment = LeadComment.builder()
                .lead(lead)
                .author(author)
                .text(text)
                .statusAtComment(lead.getStatus())
                .build();
        leadCommentRepository.save(comment);
    }

    /**
     * Joriy foydalanuvchi yoki null. Null bo'lishi mumkin: {@code /api/leads/public}
     * autentifikatsiyasiz chaqiriladi.
     */
    private User getCurrentUser() {
        return leadAccessService.currentUserOrNull();
    }

    private MarketingSource parseMarketingSource(String src) {
        if (src == null || src.isBlank()) {
            return MarketingSource.OTHER;
        }
        try {
            return MarketingSource.valueOf(src.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return MarketingSource.OTHER;
        }
    }

    private PageResponse<LeadResponse> toPageResponse(Page<Lead> leads) {
        List<Long> leadIds = leads.getContent().stream()
                .map(Lead::getId)
                .collect(Collectors.toList());
        Map<Long, Long> commentCounts = loadCommentCounts(leadIds);
        Map<Long, String> lastComments = loadLastCommentTexts(leadIds);
        // Sahifadagi barcha lidlarning eng yaqin ochiq vazifasi — bitta so'rov.
        // Denormalizatsiya (leads.next_task_due_at) ataylab qilinmadi:
        // converted/status juftligi allaqachon sinxrondan chiqib ketgan.
        Map<Long, Task> nextTasks = taskService.loadNextOpenTasks(leadIds);
        Map<Long, Long> openTaskCounts = taskService.loadOpenTaskCounts(leadIds);
        LocalDateTime now = LocalDateTime.now();

        return PageResponse.<LeadResponse>builder()
                .content(leads.getContent().stream()
                        .map(lead -> toResponse(
                                lead,
                                commentCounts.getOrDefault(lead.getId(), 0L),
                                lastComments.get(lead.getId()),
                                nextTasks.get(lead.getId()),
                                openTaskCounts.getOrDefault(lead.getId(), 0L),
                                now))
                        .collect(Collectors.toList()))
                .pageNumber(leads.getNumber())
                .pageSize(leads.getSize())
                .totalElements(leads.getTotalElements())
                .totalPages(leads.getTotalPages())
                .last(leads.isLast())
                .build();
    }

    private Map<Long, Long> loadCommentCounts(List<Long> leadIds) {
        if (leadIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> counts = new HashMap<>();
        leadCommentRepository.countByLeadIds(leadIds).forEach(row ->
                counts.put((Long) row[0], (Long) row[1]));
        return counts;
    }

    private Map<Long, String> loadLastCommentTexts(List<Long> leadIds) {
        if (leadIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> texts = new HashMap<>();
        leadCommentRepository.findLatestTextByLeadIds(leadIds).forEach(row ->
                texts.put(((Number) row[0]).longValue(), row[1] != null ? row[1].toString() : null));
        return texts;
    }

    private LeadResponse toResponse(Lead lead) {
        long commentsCount = leadCommentRepository.countByLeadId(lead.getId());
        String lastCommentText = null;
        List<LeadComment> latest = leadCommentRepository.findByLeadIdOrderByCreatedAtDesc(lead.getId());
        if (!latest.isEmpty()) {
            lastCommentText = latest.get(0).getText();
        }
        Task nextTask = taskService.loadNextOpenTasks(List.of(lead.getId())).get(lead.getId());
        long openTaskCount = taskService.loadOpenTaskCounts(List.of(lead.getId())).getOrDefault(lead.getId(), 0L);
        return toResponse(lead, commentsCount, lastCommentText, nextTask, openTaskCount, LocalDateTime.now());
    }

    private LeadResponse toResponse(
            Lead lead, long commentsCount, String lastCommentText,
            Task nextTask, long openTaskCount, LocalDateTime now) {
        String studentName = null;
        if (lead.getStudent() != null) {
            studentName = (lead.getStudent().getFirstName() != null ? lead.getStudent().getFirstName() : "")
                    + " "
                    + (lead.getStudent().getLastName() != null ? lead.getStudent().getLastName() : "");
            studentName = studentName.trim();
        }
        return LeadResponse.builder()
                .id(lead.getId())
                .uuid(lead.getUuid())
                .fullName(lead.getFullName())
                .phone(targetologPolicy.phone(lead.getPhone()))
                .parentPhone(targetologPolicy.phone(lead.getParentPhone()))
                .address(lead.getAddress())
                .course(lead.getCourse())
                .format(lead.getFormat())
                .status(lead.getStatus())
                .statusLabel(leadStageService.label(lead.getStatus()))
                .stageCategory(leadStageService.categoryOf(lead.getStatus()))
                .amount(lead.getAmount())
                .source(lead.getSource())
                .notes(lead.getNotes())
                .converted(lead.getConverted())
                .studentId(lead.getStudent() != null ? lead.getStudent().getId() : null)
                .studentName(studentName != null && !studentName.isEmpty() ? studentName : null)
                .assignedUserId(lead.getAssignedUser() != null ? lead.getAssignedUser().getId() : null)
                .assignedUserName(lead.getAssignedUser() != null
                        ? formatUserName(lead.getAssignedUser()) : null)
                .assignedAt(lead.getAssignedAt())
                .commentsCount(commentsCount)
                .lastCommentText(lastCommentText)
                .nextTaskDueAt(nextTask != null ? nextTask.getDueAt() : null)
                .nextTaskTitle(nextTask != null ? nextTask.getTitle() : null)
                .taskState(nextTask != null
                        ? LeadTaskState.resolve(nextTask.getDueAt(), now)
                        : LeadTaskState.NONE)
                .openTaskCount(openTaskCount)
                // Qoida buzilgan: bosqich vazifa talab qiladi (faqat OPEN), ochiq vazifa yo'q
                .taskMissing(openTaskCount == 0 && leadStageService.requiresTask(lead.getStatus()))
                .rejectReasonId(lead.getRejectReason() != null ? lead.getRejectReason().getId() : null)
                .rejectReasonName(lead.getRejectReason() != null ? lead.getRejectReason().getName() : null)
                .rejectComment(lead.getRejectComment())
                .rejectedAt(lead.getRejectedAt())
                .createdAt(lead.getCreatedAt())
                .updatedAt(lead.getUpdatedAt())
                .metaAdId(lead.getMetaAdId())
                .metaAdName(lead.getMetaAdName())
                .metaAdsetId(lead.getMetaAdsetId())
                .metaAdsetName(lead.getMetaAdsetName())
                .metaCampaignId(lead.getMetaCampaignId())
                .metaCampaignName(lead.getMetaCampaignName())
                .metaPlatform(lead.getMetaPlatform())
                .metaIsOrganic(lead.getMetaIsOrganic())
                .metaAttributionStatus(lead.getMetaAttributionStatus())
                .pipelineId(leadStageService.pipelineIdOf(lead.getStatus()))
                .pipelineCode(pipelineCode(leadStageService.pipelineIdOf(lead.getStatus())))
                .utmSource(lead.getUtmSource())
                .utmMedium(lead.getUtmMedium())
                .utmCampaign(lead.getUtmCampaign())
                .utmContent(lead.getUtmContent())
                .utmTerm(lead.getUtmTerm())
                .clickId(lead.getClickId())
                .landingUrl(lead.getLandingUrl())
                .referrer(lead.getReferrer())
                .firstSeenAt(lead.getFirstSeenAt())
                .build();
    }

    private LeadCommentResponse toCommentResponse(LeadComment comment) {
        return LeadCommentResponse.builder()
                .id(comment.getId())
                .leadId(comment.getLead().getId())
                .authorId(comment.getAuthor().getId())
                .authorFullName(formatUserName(comment.getAuthor()))
                .text(comment.getText())
                .statusAtComment(comment.getStatusAtComment())
                .createdAt(comment.getCreatedAt())
                .build();
    }

    private String formatUserName(User user) {
        return ((user.getFirstName() != null ? user.getFirstName() : "")
                + " "
                + (user.getLastName() != null ? user.getLastName() : "")).trim();
    }

    @Transactional(readOnly = true)
    public byte[] exportLeadsXlsx(String fromDate, String toDate, String status, Long operatorId) {
        LeadFilter filter = LeadFilter.legacy(status, null, null, null, fromDate, toDate, null, null);
        filter.setOperatorId(operatorId);
        return exportLeadsXlsx(filter);
    }

    /** Excel eksport — ro'yxat bilan BIR XIL filtr va doira (SALES_MANAGER faqat o'z lidlari). */
    @Transactional(readOnly = true)
    public byte[] exportLeadsXlsx(LeadFilter filter) {
        Specification<Lead> spec = leadFilterSpecBuilder.build(filter, leadAccessService.currentScope());
        List<Lead> leads = leadRepository.findAll(spec, Sort.by("createdAt").descending());

        List<Long> leadIds = leads.stream().map(Lead::getId).toList();
        Map<Long, Long> commentCounts = loadCommentCounts(leadIds);

        try (Workbook workbook = new XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {

            Sheet sheet = workbook.createSheet("Lidlar");

            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerFont.setColor(IndexedColors.WHITE.getIndex());

            CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);
            headerStyle.setBorderBottom(BorderStyle.THIN);
            headerStyle.setBorderTop(BorderStyle.THIN);
            headerStyle.setBorderLeft(BorderStyle.THIN);
            headerStyle.setBorderRight(BorderStyle.THIN);

            CellStyle bodyStyle = workbook.createCellStyle();
            bodyStyle.setBorderBottom(BorderStyle.THIN);
            bodyStyle.setBorderTop(BorderStyle.THIN);
            bodyStyle.setBorderLeft(BorderStyle.THIN);
            bodyStyle.setBorderRight(BorderStyle.THIN);

            CellStyle centerStyle = workbook.createCellStyle();
            centerStyle.cloneStyleFrom(bodyStyle);
            centerStyle.setAlignment(HorizontalAlignment.CENTER);

            String[] headers = {"№", "Ism", "Telefon", "Manba", "Operator", "Holat", "Izohlar soni", "Sana",
                "Rad etish sababi"};
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
            }

            java.time.format.DateTimeFormatter dateFormatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy");

            int rowIdx = 1;
            for (Lead lead : leads) {
                Row row = sheet.createRow(rowIdx);

                Cell cell0 = row.createCell(0);
                cell0.setCellValue(rowIdx);
                cell0.setCellStyle(centerStyle);

                Cell cell1 = row.createCell(1);
                cell1.setCellValue(lead.getFullName() != null ? lead.getFullName() : "");
                cell1.setCellStyle(bodyStyle);

                Cell cell2 = row.createCell(2);
                cell2.setCellValue(lead.getPhone() != null ? lead.getPhone() : "");
                cell2.setCellStyle(bodyStyle);

                Cell cell3 = row.createCell(3);
                cell3.setCellValue(translateSource(lead.getSource()));
                cell3.setCellStyle(bodyStyle);

                Cell cell4 = row.createCell(4);
                cell4.setCellValue(lead.getAssignedUser() != null ? formatUserName(lead.getAssignedUser()) : "-");
                cell4.setCellStyle(bodyStyle);

                Cell cell5 = row.createCell(5);
                cell5.setCellValue(translateStatus(lead.getStatus()));
                cell5.setCellStyle(bodyStyle);

                Cell cell6 = row.createCell(6);
                cell6.setCellValue(commentCounts.getOrDefault(lead.getId(), 0L).intValue());
                cell6.setCellStyle(centerStyle);

                Cell cell7 = row.createCell(7);
                cell7.setCellValue(lead.getCreatedAt() != null ? lead.getCreatedAt().format(dateFormatter) : "");
                cell7.setCellStyle(centerStyle);

                // V95: oxirgi ustun — eski ustunlar tartibi (va ularni o'qiydigan skriptlar) buzilmasin
                Cell cell8 = row.createCell(8);
                cell8.setCellValue(lead.getRejectReason() != null ? lead.getRejectReason().getName()
                        + (lead.getRejectComment() != null ? " — " + lead.getRejectComment() : "") : "");
                cell8.setCellStyle(bodyStyle);

                rowIdx++;
            }

            for (int i = 0; i < headers.length; i++) {
                sheet.autoSizeColumn(i);
            }

            workbook.write(out);
            return out.toByteArray();

        } catch (Exception e) {
            throw new RuntimeException("Excel fayl yaratishda xatolik", e);
        }
    }

    private String translateSource(String source) {
        if (source == null || source.isBlank()) {
            return "Boshqa";
        }
        return switch (source.trim().toUpperCase()) {
            case "INSTAGRAM" -> "Instagram";
            case "TELEGRAM" -> "Telegram";
            case "YOUTUBE" -> "YouTube";
            case "FACEBOOK" -> "Facebook";
            case "TARGET" -> "Target";
            case "SELF_CALL" -> "O'zi qo'ng'iroq";
            case "PHONE_CALL" -> "Qo'ng'iroq";
            case "FORMER_STUDENT" -> "Avvalgi o'quvchi";
            case "REFERRAL" -> "Tavsiya";
            case "WALK_IN" -> "Kelib ko'rgan";
            case "OFFLINE" -> "Oflayn";
            case "LEAD" -> "Lid";
            case "WEBSITE" -> "Veb-sayt";
            case "OTHER" -> "Boshqa";
            default -> source;
        };
    }

    /**
     * Bosqich nomi — {@code lead_stages} dan, joriy so'rov tilida.
     * Avvalgi qo'lda yozilgan {@code switch} o'rniga.
     */
    private String translateStatus(String code) {
        return code != null ? leadStageService.label(code) : null;
    }
}
