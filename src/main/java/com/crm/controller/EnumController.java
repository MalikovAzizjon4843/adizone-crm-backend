package com.crm.controller;

import com.crm.config.Messages;
import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.EnumOptionDto;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.StageCategory;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.TaskType;
import com.crm.util.SourceCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

/**
 * Enum ro'yxatlarini frontend'ga beradi — ro'yxat qo'lda takrorlanmasligi uchun.
 * Ruxsat: SecurityConfig dagi {@code anyRequest().authenticated()} — barcha
 * autentifikatsiyadan o'tgan foydalanuvchilar.
 */
@RestController
@RequestMapping("/api/enums")
@RequiredArgsConstructor
public class EnumController {

    private final Messages messages;

    @GetMapping("/payment-methods")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getPaymentMethods() {
        List<EnumOptionDto> options = Arrays.stream(PaymentMethod.values())
            .map(m -> EnumOptionDto.builder()
                .value(m.name())
                .label(m.getLabel())
                .icon(m.getIcon())
                .build())
            .toList();
        return ResponseEntity.ok(ApiResponse.success(options));
    }

    /**
     * Guruhdan chiqish sabablari ({@code reasonCode}). TRANSFERRED da {@code transferHint = true}: frontend "Guruhga
     * ko'chirish" ni taklif qilsin — qo'lda chiqarish + qo'shish to'langan davrni ko'chirmaydi.
     */
    @GetMapping(value = "/exit-reasons")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getExitReasons() {
        List<EnumOptionDto> options = Arrays.stream(ExitReasonCode.values())
            .filter(c -> c != ExitReasonCode.FROZEN && c != ExitReasonCode.AUTO_ARCHIVE)
            .map(c -> EnumOptionDto.builder()
                .value(c.name())
                .label(c.getLabel())
                .transferHint(c == ExitReasonCode.TRANSFERRED ? Boolean.TRUE : null)
                .build())
            .toList();
        return ResponseEntity.ok(ApiResponse.success(options));
    }

    @GetMapping("/task-types")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getTaskTypes() {
        List<EnumOptionDto> options = Arrays.stream(TaskType.values())
            .map(t -> EnumOptionDto.builder()
                .value(t.name())
                .label(t.getLabel())
                .icon(t.getIcon())
                .build())
            .toList();
        return ResponseEntity.ok(ApiResponse.success(options));
    }

    /** O'quvchi manbasi qiymatlari (V79) — nomi joriy til bo'yicha ({@code Accept-Language}), {@code icon} — lucide nomi. */
    @GetMapping("/student-sources")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getStudentSources() {
        return ResponseEntity.ok(ApiResponse.success(sourceOptions(SourceCatalog.STUDENT_SOURCES)));
    }

    /**
     * Lid manbalari — o'quvchi manbalari + {@code PHONE_CALL} ("Qo'ng'iroq (ilova)", avto-lid). Frontend ro'yxat va
     * nomlarni qo'lda takrorlamasin; {@code icon} — lucide nomi ({@code SourceCatalog.icon}).
     */
    @GetMapping(value = "/lead-sources")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getLeadSources() {
        return ResponseEntity.ok(ApiResponse.success(sourceOptions(SourceCatalog.LEAD_SOURCES)));
    }

    private List<EnumOptionDto> sourceOptions(java.util.Collection<String> codes) {
        return codes.stream()
            .map(s -> EnumOptionDto.builder()
                .value(s)
                .label(messages.getOrDefault("source." + s, s))
                .icon(SourceCatalog.icon(s))
                .build())
            .toList();
    }

    /**
     * Lid bosqichi toifalari (V95): ACTIVE, WON, LOST, OTHER — nomi joriy tilda, {@code color} (frontend
     * {@code LEAD_STATUS_COLOR} palitrasi) va {@code sortOrder} bilan. Har bosqichning toifasi —
     * {@code GET /api/lead-stages} dagi {@code category}.
     */
    @GetMapping(value = "/lead-stage-categories")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getLeadStageCategories() {
        List<EnumOptionDto> options = Arrays.stream(StageCategory.values())
            .sorted(java.util.Comparator.comparingInt(StageCategory::getSortOrder))
            .map(c -> EnumOptionDto.builder()
                .value(c.name())
                .label(messages.getOrDefault(c.messageKey(), c.name()))
                .color(c.getColor())
                .sortOrder(c.getSortOrder())
                .build())
            .toList();
        return ResponseEntity.ok(ApiResponse.success(options));
    }

    @GetMapping("/task-statuses")
    public ResponseEntity<ApiResponse<List<EnumOptionDto>>> getTaskStatuses() {
        List<EnumOptionDto> options = Arrays.stream(TaskStatus.values())
            .map(s -> EnumOptionDto.builder()
                .value(s.name())
                .label(s.getLabel())
                .build())
            .toList();
        return ResponseEntity.ok(ApiResponse.success(options));
    }
}
