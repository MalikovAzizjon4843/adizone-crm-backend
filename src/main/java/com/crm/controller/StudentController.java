package com.crm.controller;


import com.crm.billing.RefundPayoutService;
import com.crm.dto.request.BalanceAdjustRequest;
import com.crm.dto.request.BalanceTransferRequest;
import com.crm.dto.request.FreezeStudentRequest;
import com.crm.dto.request.PaymentStartDateRequest;
import com.crm.dto.request.RefundPayoutRequest;
import com.crm.dto.request.StudentRequest;
import com.crm.dto.request.TransferGroupRequest;
import com.crm.dto.request.UnfreezeStudentRequest;
import com.crm.dto.response.*;
import com.crm.entity.enums.StudentStatus;
import com.crm.exception.BadRequestException;
import com.crm.service.FileStorageService;
import com.crm.service.ImportService;
import com.crm.service.StudentRosterService;
import com.crm.service.StudentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/students")
@RequiredArgsConstructor
public class StudentController {

    private final StudentService studentService;
    private final StudentRosterService studentRosterService;
    private final FileStorageService fileStorageService;
    private final ImportService importService;
    private final RefundPayoutService refundPayoutService;
    private final com.crm.billing.TransferAdvisor transferAdvisor;
    private final com.crm.billing.PlannedEndService plannedEndService;

    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<StudentResponse>>> getAllStudents(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) StudentStatus status,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "trial", required = false) Boolean trial,
            @RequestParam(name = "lastTeacherId", required = false) Long lastTeacherId,
            @RequestParam(name = "sinceFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate sinceFrom,
            @RequestParam(name = "sinceTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate sinceTo,
            @RequestParam(name = "leftFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftFrom,
            @RequestParam(name = "leftTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftTo,
            @RequestParam(name = "frozenFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenFrom,
            @RequestParam(name = "frozenTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenTo) {
        return ResponseEntity.ok(ApiResponse.success(
            studentService.getAllStudents(page, size, search, status, source, trial, lastTeacherId, sinceFrom, sinceTo,
                leftFrom, leftTo, frozenFrom, frozenTo)));
    }

    @GetMapping("/{id}/groups")
    public ResponseEntity<ApiResponse<List<StudentDetailResponse.GroupSummary>>> getStudentGroupHistory(
            @PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(studentService.getStudentGroupHistory(id)));
    }

    @GetMapping("/archived")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<List<StudentResponse>>> getArchivedStudents() {
        return ResponseEntity.ok(ApiResponse.success(studentService.getArchivedStudents()));
    }

    /**
     * Har muzlatilgan yozilma: frozenFrom, guruh, ledger qoldig'i; o'quvchi bo'yicha jami. {@code frozenFrom}/
     * {@code frozenTo} — o'quvchining {@code frozenDate} (= ro'yxatdagi {@code frozenAt}) oralig'i, chegaralar kiradi.
     */
    @GetMapping("/frozen")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")
    public ResponseEntity<ApiResponse<List<FrozenStudentResponse>>> getFrozenStudents(
            @RequestParam(name = "frozenFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenFrom,
            @RequestParam(name = "frozenTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenTo) {
        return ResponseEntity.ok(ApiResponse.success(studentRosterService.getFrozenStudents(frozenFrom, frozenTo)));
    }

    @GetMapping("/{id:\\d+}")
    public ResponseEntity<ApiResponse<StudentDetailResponse>> getStudentById(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(studentService.getStudentById(id)));
    }

    @PostMapping("/{id:\\d+}/freeze/preview")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<FreezeStudentResponse>> previewFreeze(
            @PathVariable Long id,
            @RequestBody(required = false) FreezeStudentRequest request) {
        if (request == null) {
            request = new FreezeStudentRequest();
        }
        return ResponseEntity.ok(ApiResponse.success(
            studentService.previewFreeze(id, request)));
    }

    @PostMapping("/{id:\\d+}/freeze")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<FreezeStudentResponse>> freezeStudent(
            @PathVariable Long id,
            @RequestBody(required = false) FreezeStudentRequest request) {
        if (request == null) {
            request = new FreezeStudentRequest();
        }
        return ResponseEntity.ok(ApiResponse.success("O'quvchi muzlatildi",
            studentService.freezeStudent(id, request)));
    }

    /**
     * Muzlatish sanasini o'zgartirish — dry-run: davrlar bo'yicha eski / yangi qaytarim, balans va holat (hech narsa
     * yozmaydi).
     */
    @PostMapping(value = "/{id:\\d+}/freeze-date/preview")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<FreezeDateDtos.Result>> previewFreezeDateChange(
            @PathVariable(name = "id") Long id,
            @RequestBody(required = false) com.crm.dto.request.FreezeDateChangeRequest request) {
        return ResponseEntity.ok(ApiResponse.success(studentService.previewFreezeDateChange(id, request)));
    }

    /**
     * Allaqachon muzlatilgan yozilmaning muzlatish sanasini o'zgartirish (izoh majburiy): qaytarim farqi qayta
     * hisoblanadi (eski qaytarim REVERSAL, yangisi PERIOD_REFUND), audit.
     */
    @PatchMapping(value = "/{id:\\d+}/freeze-date")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<FreezeDateDtos.Result>> changeFreezeDate(
            @PathVariable(name = "id") Long id,
            @RequestBody com.crm.dto.request.FreezeDateChangeRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Muzlatish sanasi o'zgartirildi",
            studentService.changeFreezeDate(id, request)));
    }

    @PostMapping("/{id:\\d+}/unfreeze")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<StudentDetailResponse>> unfreezeStudent(
            @PathVariable Long id,
            @Valid @RequestBody UnfreezeStudentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Muzlatishdan chiqarildi",
            studentService.unfreezeStudent(id, request)));
    }

    @GetMapping("/{id:\\d+}/balance-history")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")
    public ResponseEntity<ApiResponse<List<BalanceHistoryItemDto>>> getBalanceHistory(
            @PathVariable Long id,
            @RequestParam(required = false) Long groupId,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to) {
        return ResponseEntity.ok(ApiResponse.success(
            studentService.getBalanceHistory(id, groupId, from, to)));
    }

    @PostMapping("/{id:\\d+}/balance-adjust")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<BalanceHistoryItemDto>> adjustBalance(
            @PathVariable Long id,
            @Valid @RequestBody BalanceAdjustRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Balans tuzatildi",
            studentService.adjustBalance(id, request)));
    }

    /** Billing v2 (§13 #6): guruhlar orasida qo'lda balans ko'chirish (avtomatik kesishuv yo'q). */
    @PostMapping("/{id:\\d+}/balance-transfer")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<List<BalanceHistoryItemDto>>> transferBalance(
            @PathVariable Long id,
            @Valid @RequestBody BalanceTransferRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Balans ko'chirildi",
            studentService.transferBalance(id, request)));
    }

    /**
     * Billing v2 (§13 #24): musbat balansdan pul qaytarish — kassa chiqimi bilan, sabab majburiy.
     * V86: faqat SA, faqat Direktor kassasidan (cash-and-books §0.1).
     */
    @PostMapping("/{id:\\d+}/refund-payout")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<RefundPayoutResponse>> refundPayout(
            @PathVariable Long id,
            @Valid @RequestBody RefundPayoutRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Pul qaytarildi",
            refundPayoutService.payout(id, request)));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<StudentResponse>> createStudent(
            @Valid @RequestBody StudentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success("Student created", studentService.createStudent(request)));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<StudentResponse>> updateStudent(
            @PathVariable Long id, @Valid @RequestBody StudentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Student updated", studentService.updateStudent(id, request)));
    }

    /**
     * Guruhga qo'shishdan oldin tekshiruv (frontend formani saqlashdan oldin): balansi qolgan muzlatilgan yozilma —
     * {@code USE_RESUME}; o'quvchi boshqa faol guruhda yoki oxirgi 7 kunda boshqa guruhdan chiqqan va u yerda
     * ishlatilmagan summa qolgan bo'lsa — {@code USE_TRANSFER} ogohlantirishi.
     * Bloklamaydi, hech narsa yozmaydi.
     */
    @GetMapping(value = "/{id:\\d+}/add-to-group-check")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<ManualTransferDtos.AddToGroupCheck>> addToGroupCheck(
            @PathVariable(name = "id") Long id,
            @RequestParam(name = "groupId") Long groupId,
            @RequestParam(name = "paymentStartDate", required = false)
            @org.springframework.format.annotation.DateTimeFormat(
                iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate paymentStartDate) {
        return ResponseEntity.ok(ApiResponse.success(new ManualTransferDtos.AddToGroupCheck(id, groupId,
            transferAdvisor.addToGroupAdvice(id, groupId, paymentStartDate))));
    }

    @PostMapping("/{id}/transfer-group")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<StudentDetailResponse>> transferGroup(
            @PathVariable Long id,
            @Valid @RequestBody TransferGroupRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Guruh o'zgartirildi",
            studentService.transferGroup(id, request)));
    }

    @PatchMapping("/{id}/payment-start-date")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")
    public ResponseEntity<ApiResponse<StudentDetailResponse>> updatePaymentStartDate(
            @PathVariable Long id,
            @Valid @RequestBody PaymentStartDateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("To'lov boshlanish sanasi yangilandi",
            studentService.updatePaymentStartDate(
                id, request.getGroupId(), request.getPaymentStartDate(), request.getIsTrial())));
    }

    /**
     * O'qishni tugatish sanasi (V97) — dry-run: oxirgi davr dars kunlari, soni, dars narxi, yangi summa, hozirgi hisob
     * bilan farq, qayta hisoblanadigan / yoziladigan davrlar. {@code date} berilmasa — bekor qilish preview'i.
     */
    @GetMapping(value = "/{id:\\d+}/groups/{enrollmentId:\\d+}/planned-end/preview")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<PlannedEndDtos.Preview>> previewPlannedEnd(
            @PathVariable(name = "id") Long id,
            @PathVariable(name = "enrollmentId") Long enrollmentId,
            @RequestParam(name = "date", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate date,
            @RequestParam(name = "manualAmount", required = false) java.math.BigDecimal manualAmount) {
        return ResponseEntity.ok(ApiResponse.success(plannedEndService.preview(id, enrollmentId, date, manualAmount)));
    }

    /**
     * O'qishni tugatish sanasini o'rnatish / o'zgartirish / olib tashlash ({@code date = null}). Oxirgi davr darslar
     * bo'yicha (yoki qo'lda — {@code manualAmount}, izoh majburiy); yozilgan davr farqi PERIOD_REFUND / PERIOD_CHARGE
     * bilan; sana bugun yoki o'tgan bo'lsa yozilma shu so'rovda yopiladi.
     */
    @PatchMapping(value = "/{id:\\d+}/groups/{enrollmentId:\\d+}/planned-end")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<PlannedEndDtos.Result>> updatePlannedEnd(
            @PathVariable(name = "id") Long id,
            @PathVariable(name = "enrollmentId") Long enrollmentId,
            @Valid @RequestBody com.crm.dto.request.PlannedEndRequest request) {
        return ResponseEntity.ok(ApiResponse.success("O'qishni tugatish sanasi saqlandi",
            plannedEndService.apply(id, enrollmentId, request.getDate(), request.getManualAmount(),
                request.getComment())));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<Void>> deleteStudent(@PathVariable Long id) {
        studentService.deleteStudent(id);
        return ResponseEntity.ok(ApiResponse.success("Student deactivated", null));
    }

    @GetMapping("/search")
    public ResponseEntity<ApiResponse<PageResponse<StudentResponse>>> searchStudents(
            @RequestParam String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success(studentService.searchStudents(q, page, size)));
    }

    @PostMapping("/import")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<ImportResult>> importStudentsFromFile(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Fayl yuklanmadi yoki bo'sh (multipart maydon nomi: file)");
        }
        return ResponseEntity.ok(ApiResponse.success(
            "Import tugadi",
            importService.importStudents(file)));
    }

    /** Dry-run: import bilan bir xil validatsiya, lekin bazaga hech narsa yozilmaydi. */
    @PostMapping("/import/validate")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<ImportResult>> validateStudentImportFile(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Fayl yuklanmadi yoki bo'sh (multipart maydon nomi: file)");
        }
        return ResponseEntity.ok(ApiResponse.success(
            "Tekshiruv tugadi",
            importService.validateStudents(file)));
    }

    @GetMapping("/import/template")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<byte[]> downloadStudentImportTemplate() {
        byte[] body = importService.buildStudentImportTemplate();
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"oquvchilar_shablon.xlsx\"")
            .contentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(body);
    }

    @GetMapping("/export")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<byte[]> exportStudents() {
        byte[] csv = studentService.exportStudentsCsv();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("text/csv"));
        headers.setContentDispositionFormData("attachment", "students.csv");
        return ResponseEntity.ok().headers(headers).body(csv);
    }

    @PostMapping("/{id:\\d+}/photo")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<StudentResponse>> uploadPhoto(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file) {
        try {
            String filename = UUID.randomUUID() + "_student_" + id + ".jpg";
            String photoUrl = fileStorageService.saveImage(file, filename);
            return ResponseEntity.ok(ApiResponse.success("Rasm saqlandi",
                    studentService.updatePhoto(id, photoUrl)));
        } catch (Exception e) {
            if (e instanceof BadRequestException) {
                throw (BadRequestException) e;
            }
            throw new BadRequestException("Rasm yuklashda xatolik");
        }
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getStats(
            @RequestParam(name = "sinceFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate sinceFrom,
            @RequestParam(name = "sinceTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate sinceTo,
            @RequestParam(name = "leftFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftFrom,
            @RequestParam(name = "leftTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftTo,
            @RequestParam(name = "frozenFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenFrom,
            @RequestParam(name = "frozenTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate frozenTo) {
        return ResponseEntity.ok(ApiResponse.success(
            studentService.getStudentStats(sinceFrom, sinceTo, leftFrom, leftTo, frozenFrom, frozenTo)));
    }

    // Ketgan o'quvchilar (LEFT, GRADUATED): oxirgi guruh, chiqish sanasi va sababi bilan.
    // leftFrom/leftTo — leaveDate (= ro'yxatdagi leftAt) oralig'i, chegaralar kiradi.
    @GetMapping("/left")
    public ResponseEntity<ApiResponse<List<LeftStudentResponse>>> getLeftStudents(
            @RequestParam(name = "lastTeacherId", required = false) Long lastTeacherId,
            @RequestParam(name = "leftFrom", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftFrom,
            @RequestParam(name = "leftTo", required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate leftTo) {
        return ResponseEntity.ok(ApiResponse.success(
            studentRosterService.getLeftStudents(lastTeacherId, leftFrom, leftTo)));
    }

    // Probniy o'quvchilar (TRIAL payment status)
    @GetMapping("/trial")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getTrialStudents() {
        return ResponseEntity.ok(ApiResponse.success(
            studentService.getTrialStudents()));
    }

    // Student status history
    @GetMapping("/{id}/history")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getHistory(
            @PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(
            studentService.getStudentHistory(id)));
    }
}
