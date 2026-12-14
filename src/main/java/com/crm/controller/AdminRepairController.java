package com.crm.controller;

import com.crm.billing.LastPeriodRepairService;
import com.crm.billing.ManualTransferDetectionService;
import com.crm.billing.ManualTransferRepairService;
import com.crm.billing.TransferCarryRepairService;
import com.crm.dto.request.TransferCarryRepairRequest;
import com.crm.dto.response.TransferCarryDtos;
import com.crm.dto.request.ManualTransferRepairRequest;
import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.ManualTransferDtos;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.RequestBody;
import java.time.LocalDate;
import com.crm.dto.response.GroupEndDateDtos;
import com.crm.dto.response.LeadMissingTaskRepairResult;
import com.crm.exception.CodedException;
import org.springframework.http.HttpStatus;
import com.crm.service.GroupService;
import com.crm.service.LeadService;
import com.crm.service.LeadTaskRepairService;
import com.crm.service.TeacherProfileSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/repair")
@RequiredArgsConstructor
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminRepairController {

    private final TeacherProfileSyncService teacherProfileSyncService;
    private final GroupService groupService;
    private final LeadService leadService;
    private final LeadTaskRepairService leadTaskRepairService;
    private final LastPeriodRepairService lastPeriodRepairService;
    private final ManualTransferDetectionService manualTransferDetectionService;
    private final ManualTransferRepairService manualTransferRepairService;
    private final TransferCarryRepairService transferCarryRepairService;

    @PostMapping("/link-teacher-users")
    public ResponseEntity<ApiResponse<Map<String, Object>>> linkTeacherUsers() {
        return ResponseEntity.ok(ApiResponse.success(
            "O'qituvchi-user bog'lanishi tiklandi",
            teacherProfileSyncService.repairTeacherLinks()));
    }

    @PostMapping("/link-timetable-rooms")
    public ResponseEntity<ApiResponse<Map<String, Integer>>> linkTimetableRooms() {
        return ResponseEntity.ok(ApiResponse.success(
            "Timetable xonalari guruhdan bog'landi",
            groupService.linkTimetableRoomsFromGroups()));
    }

    /**
     * Mavjud vazifasiz lidlar: {@code requires_task} bosqichda, ochiq vazifasi yo'q — "Bog'lanish" vazifasi
     * (mas'ulga, u yo'q bo'lsa standart mas'ulga biriktirib). {@code dryRun} standart TRUE — avval ko'rib chiqing.
     */
    @PostMapping("/leads-missing-tasks")
    public ResponseEntity<ApiResponse<LeadMissingTaskRepairResult>> repairLeadsMissingTasks(
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun) {
        return ResponseEntity.ok(ApiResponse.success(
            dryRun ? "Ko'rib chiqish (hech narsa yozilmadi)" : "Vazifasiz lidlar tuzatildi",
            leadTaskRepairService.repairMissingTasks(dryRun)));
    }

    /**
     * Oxirgi davr darslar bo'yicha (buyurtmachi qoidasi 2026-10-10): qoida oldidan to'liq narx bilan yozilgan, guruh
     * tugash sanasi ichiga tushadigan davrlar. {@code dryRun} standart TRUE — farqlar ro'yxati, hech narsa yozilmaydi;
     * {@code false} — farq PERIOD_CHARGE / PERIOD_REFUND bilan qo'llanadi (har yozilma alohida tranzaksiyada).
     */
    @PostMapping(value = "/prorate-last-periods")
    public ResponseEntity<ApiResponse<GroupEndDateDtos.Repair>> prorateLastPeriods(
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun) {
        return ResponseEntity.ok(ApiResponse.success(
            dryRun ? "Ko'rib chiqish (hech narsa yozilmadi)" : "Oxirgi davrlar qayta hisoblandi",
            lastPeriodRepairService.repair(dryRun)));
    }

    /**
     * Qo'lda ko'chirishlar (chiqarish TRANSFERRED + ±7 kun ichida boshqa guruhga yozilma): o'quvchi bo'yicha vaqt
     * tartibida juftliklar va tasnif (TRANSFER_OK / NO_LOSS / AFFECTED / UNCLEAR), jami AFFECTED summasi. Faqat o'qiydi.
     * SQL ko'rinishi — docs/ops/exit-readd-detect.sql. Standart oraliq — oxirgi 60 kun.
     */
    @GetMapping(value = "/manual-transfers")
    public ResponseEntity<ApiResponse<ManualTransferDtos.Report>> manualTransfers(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(ApiResponse.success(manualTransferDetectionService.detect(from, to)));
    }

    /**
     * Qo'lda ko'chirishni transfer natijasiga tenglash: {@code pairs} yoki {@code classification = "AFFECTED"}.
     * {@code dryRun} standart TRUE — aynan o'sha hisob rollback bilan (oldin/keyin holat); {@code false} — har juftlik
     * alohida tranzaksiyada qo'llanadi. Idempotent. Kassa va to'lovlarga tegmaydi.
     */
    @PostMapping(value = "/merge-into-transfer")
    public ResponseEntity<ApiResponse<ManualTransferDtos.RepairResult>> mergeIntoTransfer(
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @RequestBody ManualTransferRepairRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
            dryRun ? "Ko'rib chiqish (hech narsa yozilmadi)" : "Qo'lda ko'chirishlar transfer'ga tenglandi",
            manualTransferRepairService.repair(request, dryRun)));
    }

    /**
     * Guruhga ko'chirishda yangi yozilmaga o'tmagan joriy davr (V100) — dryRun hisobot: nomzod yozilmalar, manba davr,
     * muzlatish / chiqish sanasi, kutilgan qaytarim, hozirgi va yangi balans. Aynan apply kodi ROLLBACK bilan; hech narsa
     * yozilmaydi. SQL ko'rinishi — docs/ops/transfer-carried-periods.sql.
     */
    @GetMapping(value = "/transfer-carried-periods")
    public ResponseEntity<ApiResponse<TransferCarryDtos.Report>> transferCarriedPeriods() {
        return ResponseEntity.ok(ApiResponse.success("Ko'rib chiqish (hech narsa yozilmadi)",
            transferCarryRepairService.repair(null, true)));
    }

    /**
     * Ko'chirilgan davrni yozish va muzlatilgan yozilmaga qaytarimni tiklash. {@code dryRun} standart TRUE; {@code false}
     * — har yozilma alohida tranzaksiyada. Body ixtiyoriy: {@code {studentGroupIds: [...]}}. Idempotent. Kassa va
     * to'lovlarga tegmaydi.
     */
    @PostMapping(value = "/transfer-carried-periods")
    public ResponseEntity<ApiResponse<TransferCarryDtos.Report>> repairTransferCarriedPeriods(
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @RequestBody(required = false) TransferCarryRepairRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
            dryRun ? "Ko'rib chiqish (hech narsa yozilmadi)" : "Ko'chirilgan davrlar tiklandi",
            transferCarryRepairService.repair(request, dryRun)));
    }

    @PostMapping("/migrate-lead-statuses")
    public ResponseEntity<ApiResponse<Map<String, Object>>> migrateLeadStatuses() {
        return ResponseEntity.ok(ApiResponse.success(
            "Lead statuslari yangilandi",
            leadService.migrateLeadStatuses()));
    }

    /**
     * Billing v2: to'lov sanalari, davrlar va ledger endi accrual + snapshot dan hosila
     * (docs/design/billing-v2.md §10.2). Eski ta'mirlash amallari ledgerga qo'lda
     * PERIOD_CHARGE yozardi va accrual bilan to'qnashardi — 410, o'rniga /api/admin/billing/*.
     */
    @PostMapping({"/recalculate-payment-dates", "/fix-payment-periods", "/rebuild-monthly-ledger"})
    public ResponseEntity<ApiResponse<Void>> removedBillingRepairs() {
        throw new CodedException(HttpStatus.GONE, "billing.endpoint.gone", "/api/admin/billing");
    }

    @GetMapping("/verify-balances")
    public ResponseEntity<ApiResponse<Void>> removedVerifyBalances() {
        throw new CodedException(HttpStatus.GONE, "billing.endpoint.gone", "/api/admin/billing/verify");
    }

    /**
     * Eski o'quvchilarda createdBy/attributedUserId NULL qoladi —
     * bonus faqat yangi yozuvlar uchun hisoblanadi.
     */
    @PostMapping("/note-student-attribution")
    public ResponseEntity<ApiResponse<Map<String, Object>>> noteStudentAttribution() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message",
            "Mavjud o'quvchilarda createdBy NULL bo'lsa o'zgartirilmaydi; bonus faqat yangi yozuvlarga");
        result.put("action", "none");
        return ResponseEntity.ok(ApiResponse.success("Student attribution policy", result));
    }
}
