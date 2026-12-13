package com.crm.controller;

import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.AuditLogResponse;
import com.crm.dto.response.PageResponse;
import com.crm.service.AuditLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Audit izlarini o'qish. Yozish avtomatik — {@code com.crm.audit.AuditAspect} ({@code @Audited}) va
 * {@code com.crm.audit.HttpAuditFilter} (deyarli har bir o'zgartiruvchi so'rov, V99).
 *
 * <p>Ikki yo'l bir xil: {@code /api/audit} (yangi) va {@code /api/audit-logs} (eski frontend). To'liq ro'yxat,
 * facets va eksport faqat SUPER_ADMIN uchun: unda barcha xodimlarning amallari ko'rinadi. Bitta obyekt tarixini
 * ADMIN ham ko'ra oladi.
 */
@RestController
@RequestMapping(path = {"/api/audit", "/api/audit-logs"})
@RequiredArgsConstructor
public class AuditLogController {

    private final AuditLogService auditLogService;

    /**
     * Filtrlar hammasi ixtiyoriy; ro'yxatlar — takroriy parametr yoki vergul bilan
     * ({@code module=payments,cash&action=PAYMENT}).
     */
    @GetMapping
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<PageResponse<AuditLogResponse>>> search(
            @RequestParam(name = "module", required = false) List<String> module,
            @RequestParam(name = "action", required = false) List<String> action,
            @RequestParam(name = "userId", required = false) List<Long> userId,
            @RequestParam(name = "role", required = false) List<String> role,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "httpMethod", required = false) List<String> httpMethod,
            @RequestParam(name = "success", required = false) Boolean success,
            @RequestParam(name = "statusCode", required = false) Integer statusCode,
            @RequestParam(name = "entityType", required = false) String entityType,
            @RequestParam(name = "entityId", required = false) Long entityId,
            @RequestParam(name = "from", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size) {
        AuditLogService.Filter filter = filter(module, action, userId, role, source, httpMethod, success,
            statusCode, entityType, entityId, from, to, q);
        return ResponseEntity.ok(ApiResponse.success(auditLogService.search(filter, page, size)));
    }

    /** Filtr variantlari soni bilan (modullar, amallar, foydalanuvchilar, rollar, manba, metod, natija). */
    @GetMapping(path = "/facets")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> facets(
            @RequestParam(name = "from", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(ApiResponse.success(auditLogService.facets(from, to)));
    }

    /**
     * Joriy filtr bo'yicha CSV (standart) yoki XLSX. O'zi ham EXPORT sifatida audit qilinadi (HttpAuditFilter,
     * {@code /api/**}{@code /export}).
     */
    @GetMapping(path = "/export")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<byte[]> export(
            @RequestParam(name = "format", defaultValue = "csv") String format,
            @RequestParam(name = "module", required = false) List<String> module,
            @RequestParam(name = "action", required = false) List<String> action,
            @RequestParam(name = "userId", required = false) List<Long> userId,
            @RequestParam(name = "role", required = false) List<String> role,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "httpMethod", required = false) List<String> httpMethod,
            @RequestParam(name = "success", required = false) Boolean success,
            @RequestParam(name = "statusCode", required = false) Integer statusCode,
            @RequestParam(name = "entityType", required = false) String entityType,
            @RequestParam(name = "entityId", required = false) Long entityId,
            @RequestParam(name = "from", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false)
                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "q", required = false) String q) {
        AuditLogService.Filter filter = filter(module, action, userId, role, source, httpMethod, success,
            statusCode, entityType, entityId, from, to, q);
        boolean xlsx = "xlsx".equals(format.toLowerCase(Locale.ROOT));
        byte[] body = auditLogService.export(filter, xlsx ? "xlsx" : "csv");
        String filename = "audit_" + LocalDate.now() + (xlsx ? ".xlsx" : ".csv");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(xlsx
            ? MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
            : MediaType.parseMediaType("text/csv; charset=UTF-8"));
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"");
        return ResponseEntity.ok().headers(headers).body(body);
    }

    /** Bitta obyekt tarixi, masalan /entity/Student/16. */
    @GetMapping(path = "/entity/{entityType}/{entityId}")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<List<AuditLogResponse>>> getEntityHistory(
            @PathVariable(name = "entityType") String entityType,
            @PathVariable(name = "entityId") Long entityId) {
        return ResponseEntity.ok(ApiResponse.success(
            auditLogService.getEntityHistory(entityType, entityId)));
    }

    @GetMapping(path = "/filters")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getFilters() {
        return ResponseEntity.ok(ApiResponse.success(auditLogService.getFilterOptions()));
    }

    private static AuditLogService.Filter filter(List<String> module, List<String> action, List<Long> userId,
                                                 List<String> role, String source, List<String> httpMethod,
                                                 Boolean success, Integer statusCode, String entityType,
                                                 Long entityId, LocalDate from, LocalDate to, String q) {
        return AuditLogService.Filter.builder()
            .modules(module).actions(action).userIds(userId).roles(role).source(source)
            .httpMethods(httpMethod).success(success).statusCode(statusCode)
            .entityType(entityType).entityId(entityId).from(from).to(to).q(q)
            .build();
    }
}
