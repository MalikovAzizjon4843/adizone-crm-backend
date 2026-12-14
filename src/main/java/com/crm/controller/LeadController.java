package com.crm.controller;

import com.crm.dto.request.LeadAssignRequest;
import com.crm.dto.request.LeadBulkAssignRequest;
import com.crm.dto.request.LeadBulkDeleteRequest;
import com.crm.dto.request.LeadBulkStatusRequest;
import com.crm.dto.request.LeadAmountRequest;
import com.crm.dto.request.LeadCommentRequest;
import com.crm.dto.request.LeadConvertRequest;
import com.crm.dto.request.LeadCreateRequest;
import com.crm.dto.request.LeadFilter;
import com.crm.dto.request.LeadNoteRequest;
import com.crm.dto.request.LeadRequest;
import com.crm.dto.request.LeadStatusRequest;
import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.LeadCommentResponse;
import com.crm.dto.response.LeadBulkAssignResponse;
import com.crm.dto.response.LeadBulkDeleteResponse;
import com.crm.dto.response.LeadBulkStatusResponse;
import com.crm.dto.response.LeadConvertResponse;
import com.crm.dto.response.LeadOperatorResponse;
import com.crm.dto.response.LeadResponse;
import com.crm.dto.response.LeadKanbanStatsResponse;
import com.crm.dto.response.LeadStatsResponse;
import com.crm.dto.response.LeadNoteResponse;
import com.crm.dto.response.LeadStatusHistoryResponse;
import com.crm.dto.response.LeadWithoutTaskStatsResponse;
import com.crm.dto.response.PageResponse;
import com.crm.dto.response.TaskResponse;
import com.crm.service.LeadAccessService;
import com.crm.service.LeadBulkAssignService;
import com.crm.service.LeadBulkStatusService;
import com.crm.service.LeadHardDeleteService;
import com.crm.service.LeadService;
import com.crm.service.LeadFeedService;
import com.crm.service.LeadTimelineService;
import com.crm.service.TaskService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * Lidlar API.
 *
 * <p>Ruxsat sinf darajasida beriladi: ADMIN/SUPER_ADMIN hamma lidni ko'radi,
 * SALES_MANAGER faqat o'ziga biriktirilganini — doira {@code LeadService}
 * ichida {@code LeadAccessService} orqali majburlanadi, endpointlarda
 * qo'shimcha shart yozilmaydi.
 *
 * <p>Ko'rinmaydigan (begona) lid — 404 ({@code LeadAccessService.assertCanAccessLead}). Agregat endpointlar
 * ({@code /stats}, {@code /operators}) metod darajasida toraytirilgan: ular butun bazani ko'rsatadi, shuning
 * uchun operatorga berilmaydi. {@code /export} — doira bilan (operator faqat o'zinikini oladi).
 */
@RestController
@RequestMapping("/api/leads")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER')")
public class LeadController {

    private final LeadService leadService;
    private final LeadBulkAssignService leadBulkAssignService;
    private final LeadBulkStatusService leadBulkStatusService;
    private final LeadTimelineService leadTimelineService;
    private final LeadFeedService leadFeedService;
    private final TaskService taskService;
    private final LeadHardDeleteService leadHardDeleteService;
    private final LeadAccessService leadAccessService;
    private final com.crm.service.MetaAdOptionsService metaAdOptionsService;
    private final com.crm.service.UtmLinkService utmLinkService;

    /** Ochiq forma — sinf darajasidagi rol tekshiruvi bu yerda bekor qilinadi. */
    @PostMapping("/public")
    @PreAuthorize("permitAll()")
    public ResponseEntity<ApiResponse<LeadResponse>> createPublicLead(
            @Valid @RequestBody LeadRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(
                        "Ariza qabul qilindi", leadService.createLead(request)));
    }

    /**
     * Xodim tomonidan lid yaratish — kanbandagi tez qo'shish.
     * Ruxsat sinf darajasidan: SUPER_ADMIN, ADMIN, SALES_MANAGER.
     * Ochiq sayt formasi uchun alohida {@code POST /public} bor.
     */
    @PostMapping
    public ResponseEntity<ApiResponse<LeadResponse>> createLead(
            @Valid @RequestBody LeadCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                "Lid yaratildi", leadService.createLeadByStaff(request)));
    }

    /**
     * Lidlar ro'yxati. Filtr — {@link LeadFilter} (kanban hisoblagichi va eksport bilan bir xil): {@code stages,
     * categories, sources, assignees (+unassigned), createdBy, createdFrom/createdTo, tasks, amountMin/amountMax,
     * phone, name, format (+none), rejectReasons (+none)}; ko'p qiymatlilari takrorlanuvchi parametr. Eski
     * parametrlar ({@code status, search, assignedUserId, unassigned, fromDate, toDate, source, stageId}) ham ishlaydi.
     */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<LeadResponse>>> getAll(
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @ModelAttribute LeadFilter filter) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getAll(page, size, filter)));
    }

    /**
     * Excel eksport. Doira {@code LeadService} da ({@link com.crm.service.LeadScope}): SA, ADMIN, SALES_HEAD — hammasi;
     * SALES_MANAGER — faqat o'z lidlari ({@code operatorId} e'tiborga olinmaydi). Filtr — {@code GET /api/leads}
     * bilan bir xil ({@link LeadFilter}); eski {@code operatorId} = {@code assignedUserId}.
     */
    @GetMapping("/export")
    public ResponseEntity<byte[]> exportLeads(@ModelAttribute LeadFilter filter) {
        byte[] xlsx = leadService.exportLeadsXlsx(filter);
        String filename = "lidlar_" + LocalDate.now() + ".xlsx";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename + "\"");
        return ResponseEntity.ok().headers(headers).body(xlsx);
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD')")
    public ResponseEntity<ApiResponse<LeadStatsResponse>> getStats(
            @RequestParam(name = "pipelineId", required = false) String pipelineId) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getStats(pipelineId)));
    }

    /**
     * Vazifasiz lidlar: bosqich bo'yicha soni + sahifali ro'yxat. {@code /stats} dan farqli
     * SALES_MANAGER ga ham ochiq — javob uning o'z lidlari bilan cheklanadi.
     * {@code status} — faqat ro'yxat filtri; {@code requiredOnly} — faqat {@code requires_task} bosqichlar.
     */
    @GetMapping("/stats/without-task")
    public ResponseEntity<ApiResponse<LeadWithoutTaskStatsResponse>> getWithoutTaskStats(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "requiredOnly", required = false) Boolean requiredOnly,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "pipelineId", required = false) String pipelineId) {
        return ResponseEntity.ok(ApiResponse.success(
                leadService.getWithoutTaskStats(status, requiredOnly, page, size, pipelineId)));
    }

    /**
     * Kanban sarlavhalari. {@code /stats} dan farqli, bu SALES_MANAGER ga
     * ham ochiq: javob uning o'z lidlari bilan cheklanadi.
     *
     * <p>Filtrlar ixtiyoriy va {@code GET /api/leads} bilan BIR XIL semantikada — ustun sonlari
     * filtrli kanbanga mos keladi ({@link LeadFilter}). {@code stages} / {@code stageId} / {@code categories} berilsa
     * faqat shu ustunlar qaytadi. Parametrsiz chaqiruv avvalgidek ishlaydi.
     */
    /**
     * Filtr uchun Meta reklamalari va kampaniyalari (V98), lid soni bilan; {@code withoutAd} — reklamasiz Meta lidlari.
     * Doira ro'yxat bilan bir xil (SALES_MANAGER — o'z lidlari). Filtr: {@code ?ads=<ad_id>&campaigns=<campaign_id>},
     * {@code none} — reklamasiz.
     */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping(value = "/ad-options")
    public ResponseEntity<ApiResponse<com.crm.dto.response.MetaAdDtos.AdOptions>> adOptions() {
        return ResponseEntity.ok(ApiResponse.success(metaAdOptionsService.options()));
    }

    /**
     * Filtr uchun sayt UTM qiymatlari (V101), lid soni bilan: {@code sources, mediums, campaigns, contents} va
     * {@code withoutUtm}. Doira va voronka ({@code pipelineId}, standart — default) ro'yxat bilan bir xil.
     */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping(value = "/utm-options")
    public ResponseEntity<ApiResponse<com.crm.dto.response.UtmDtos.UtmOptions>> utmOptions(
            @RequestParam(name = "pipelineId", required = false) String pipelineId) {
        return ResponseEntity.ok(ApiResponse.success(utmLinkService.options(pipelineId)));
    }

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/kanban-stats")
    public ResponseEntity<ApiResponse<LeadKanbanStatsResponse>> getKanbanStats(@ModelAttribute LeadFilter filter) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getKanbanStats(filter)));
    }

    /** Tayinlash ro'yxati uchun — ma'muriyat va sotuv bo'limi rahbari; TARGETOLOG — faqat filtr uchun (o'qish, V103). */
    @GetMapping("/operators")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','TARGETOLOG')")
    public ResponseEntity<ApiResponse<List<LeadOperatorResponse>>> getOperators() {
        return ResponseEntity.ok(ApiResponse.success(leadService.getOperators()));
    }

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{id:\\d+}")
    public ResponseEntity<ApiResponse<LeadResponse>> getById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getById(id)));
    }

    /**
     * Mas'ulni biriktirish / almashtirish / olib tashlash — faqat SUPER_ADMIN va SALES_HEAD (buyurtmachi 11.10.2026;
     * SecurityConfig da ham aynan shu). ADMIN va SALES_MANAGER — 403.
     */
    @PatchMapping(value = "/{id:\\d+}/assign")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','SALES_HEAD')")
    public ResponseEntity<ApiResponse<LeadResponse>> assignLead(
            @PathVariable Long id,
            @RequestBody LeadAssignRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Operator biriktirildi",
                leadService.assignLead(id, request)));
    }

    /**
     * Ommaviy biriktirish (SUPER_ADMIN, SALES_HEAD): {@code {leadIds: [1–200], userId}}. Har lid alohida tranzaksiyada
     * yagona biriktirish mantig'i bilan ({@link LeadService#assignLead}); javob — assigned / skipped / failed.
     */
    @PostMapping(value = "/bulk-assign")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','SALES_HEAD')")
    public ResponseEntity<ApiResponse<LeadBulkAssignResponse>> bulkAssign(
            @RequestBody LeadBulkAssignRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Lidlar biriktirildi",
                leadBulkAssignService.bulkAssign(request)));
    }

    /**
     * Ommaviy bosqich o'zgartirish (sotuv rollari): {@code {leadIds: [1–200], status, amount?, rejectReasonId?,
     * rejectComment?}}. Har lid alohida tranzaksiyada yagona {@link LeadService#updateStatus} mantig'i bilan; rad etish
     * bosqichida sabab majburiy (so'rov darajasida 400). Javob — updated / skipped / failed. SALES_MANAGER — faqat
     * o'z lidlari (begonasi {@code failed: lead.notFound}).
     */
    @PostMapping(value = "/bulk-status")
    public ResponseEntity<ApiResponse<LeadBulkStatusResponse>> bulkStatus(
            @RequestBody LeadBulkStatusRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Bosqich yangilandi",
                leadBulkStatusService.bulkStatus(request)));
    }

    /**
     * Lidni BUTUNLAY o'chirish (faqat SUPER_ADMIN; SecurityConfig da ham). Lid va unga bog'liq hamma narsa
     * ({@code docs/ops/lead-hard-delete.sql} bilan bir xil). O'quvchiga aylantirilgan / to'lovi bor lid — 409
     * ({@code lead.delete.converted}, {@code lead.delete.hasPayment}).
     */
    @DeleteMapping(value = "/{id:\\d+}")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteLead(@PathVariable(name = "id") Long id) {
        leadHardDeleteService.delete(id, leadAccessService.getCurrentUserOrThrow(),
                LeadHardDeleteService.Mode.SINGLE);
        return ResponseEntity.ok(ApiResponse.success("Lid o'chirildi", null));
    }

    /** Ommaviy o'chirish (faqat SUPER_ADMIN): {@code {leadIds: [1–200]}}; javob — deleted / skipped (sabab bilan). */
    @PostMapping(value = "/bulk-delete")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<LeadBulkDeleteResponse>> bulkDelete(
            @RequestBody LeadBulkDeleteRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                leadHardDeleteService.bulkDelete(request != null ? request.getLeadIds() : null,
                        leadAccessService.getCurrentUserOrThrow())));
    }

    /**
     * Bosqich summa talab qilsa, {@code amount} majburiy bo'ladi. Bosqich vazifa talab qilsa
     * ({@code requires_task}) va lidda ochiq vazifa bo'lmasa — {@code nextTask} majburiy
     * (400 {@code lead.task.required}). Rad etish bosqichiga o'tishda {@code rejectReasonId} majburiy
     * (400 {@code lead.rejectReason.required}), sabab {@code requiresComment} bo'lsa {@code rejectComment} ham (V95).
     * Kanban drag ham shu endpoint.
     */
    @PatchMapping("/{id:\\d+}/status")
    public ResponseEntity<ApiResponse<LeadResponse>> updateStatus(
            @PathVariable Long id,
            @Valid @RequestBody LeadStatusRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Status yangilandi",
                leadService.updateStatus(id, request.getStatus(), request.getAmount(), request.getNextTask(),
                        com.crm.service.LeadRejectInput.of(request.getRejectReasonId(), request.getRejectComment()),
                        true)));
    }

    /**
     * Summani bosqichdan mustaqil tuzatish. {@code amount: null} — olib
     * tashlash, lekin lid to'lov bosqichida bo'lsa bunga ruxsat yo'q.
     */
    @PatchMapping("/{id:\\d+}/amount")
    public ResponseEntity<ApiResponse<LeadResponse>> updateAmount(
            @PathVariable Long id,
            @Valid @RequestBody LeadAmountRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Summa yangilandi",
                leadService.updateAmount(id, request.getAmount())));
    }

    @PostMapping("/{id:\\d+}/comments")
    public ResponseEntity<ApiResponse<LeadCommentResponse>> addComment(
            @PathVariable Long id,
            @Valid @RequestBody LeadCommentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                "Izoh qo'shildi",
                leadService.addComment(id, request)));
    }

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{id:\\d+}/comments")
    public ResponseEntity<ApiResponse<PageResponse<LeadCommentResponse>>> getComments(
            @PathVariable Long id,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getComments(id, page, size)));
    }

    /** Lid kartasidagi vazifalar: ochiqlar yuqorida, keyin yopilganlar. */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{id:\\d+}/tasks")
    public ResponseEntity<ApiResponse<List<TaskResponse>>> getTasks(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(taskService.getByLead(id)));
    }

    /**
     * Lid "Lenta"si — bitta xronologik oqim ({@link LeadFeedService}): CREATED, STAGE_CHANGED, ASSIGNEE_CHANGED,
     * FIELD_CHANGED, COMMENT, NOTE, TASK_CREATED / TASK_DONE / TASK_CANCELLED / TASK_RESCHEDULED, CALL, CONVERTED.
     * Kursorli: {@code ?before=<nextBefore>&limit=50}; javob {@code {items, nextBefore, hasMore, openTasks}}.
     *
     * <p>ESKI shakl (deprecated, hozirgi frontend uchun): {@code page}/{@code size} berilsa va {@code before}/{@code limit}
     * berilmasa — {@link LeadTimelineService} ning {@code {items, page, openTasks}} javobi o'zgarishsiz.
     */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{id:\\d+}/timeline")
    public ResponseEntity<ApiResponse<Object>> getTimeline(
            @PathVariable(name = "id") Long id,
            @RequestParam(name = "before", required = false) String before,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size) {
        boolean legacy = (page != null || size != null) && before == null && limit == null;
        if (legacy) {
            return ResponseEntity.ok(ApiResponse.success(leadTimelineService.getTimeline(
                    id, page != null ? page : 0, size != null ? size : 50)));
        }
        return ResponseEntity.ok(ApiResponse.success(leadFeedService.getFeed(id, before, limit)));
    }

    @PostMapping("/{leadId:\\d+}/notes")
    public ResponseEntity<ApiResponse<LeadNoteResponse>> addNote(
            @PathVariable Long leadId,
            @Valid @RequestBody LeadNoteRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                "Izoh qo'shildi", leadService.addNote(leadId, request)));
    }

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{leadId:\\d+}/notes")
    public ResponseEntity<ApiResponse<List<LeadNoteResponse>>> getNotes(
            @PathVariable Long leadId) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getNotes(leadId)));
    }

    /** Faqat muallif. */
    @PutMapping("/notes/{id:\\d+}")
    public ResponseEntity<ApiResponse<LeadNoteResponse>> updateNote(
            @PathVariable Long id,
            @Valid @RequestBody LeadNoteRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                "Izoh yangilandi", leadService.updateNote(id, request)));
    }

    /** Muallif yoki SUPER_ADMIN/ADMIN. */
    @DeleteMapping("/notes/{id:\\d+}")
    public ResponseEntity<ApiResponse<Void>> deleteNote(@PathVariable Long id) {
        leadService.deleteNote(id);
        return ResponseEntity.ok(ApiResponse.success("Izoh o'chirildi", null));
    }

    /** Bosqich o'tishlari tarixi — yangidan eskiga. */
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping("/{id:\\d+}/history")
    public ResponseEntity<ApiResponse<List<LeadStatusHistoryResponse>>> getHistory(
            @PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(leadService.getHistory(id)));
    }

    /**
     * Tana endi MAJBURIY: {@code studyFormat} siz lid qaysi konvert
     * bosqichiga tushishini aniqlab bo'lmaydi. Avval {@code required = false}
     * edi va {@code @Valid} ham yo'q edi — ikkalasi ham tuzatildi.
     */
    @PostMapping("/{id:\\d+}/convert")
    public ResponseEntity<ApiResponse<LeadConvertResponse>> convertToStudent(
            @PathVariable Long id,
            @Valid @RequestBody LeadConvertRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                "O'quvchiga o'tkazildi",
                leadService.convertToStudent(id, request)));
    }
}
