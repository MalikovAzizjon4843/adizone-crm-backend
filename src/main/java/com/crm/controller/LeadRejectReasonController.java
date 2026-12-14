package com.crm.controller;

import com.crm.dto.request.LeadRejectReasonRequest;
import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.LeadRejectReasonResponse;
import com.crm.service.LeadRejectReasonService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Lidni rad etish sabablari (V95).
 *
 * <ul>
 *   <li>{@code GET} — sotuv rollari, faqat faollar (rad etish oynasi uchun); {@code ?all=true} — nofaollari bilan,
 *       faqat SUPER_ADMIN / ADMIN (boshqa rol — 403 {@code leadRejectReason.allForbidden});</li>
 *   <li>{@code POST}, {@code PATCH /{id}} — SUPER_ADMIN, ADMIN: nom, {@code requiresComment}, tartib, faol/nofaol.</li>
 * </ul>
 * Haqiqiy DELETE yo'q — sabab tarixda (FK) qoladi, o'chirish o'rniga {@code isActive = false}.
 */
@RestController
@RequestMapping(value = "/api/leads/reject-reasons")
@RequiredArgsConstructor
@PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER')")
public class LeadRejectReasonController {

    private final LeadRejectReasonService service;

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping
    public ResponseEntity<ApiResponse<List<LeadRejectReasonResponse>>> list(
            @RequestParam(name = "all", required = false, defaultValue = "false") boolean all,
            @RequestParam(name = "pipelineId", required = false) Long pipelineId) {
        return ResponseEntity.ok(ApiResponse.success(service.list(all, pipelineId)));
    }

    @PostMapping
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<LeadRejectReasonResponse>> create(
            @RequestBody LeadRejectReasonRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
            "Sabab yaratildi", service.create(request)));
    }

    @PatchMapping(value = "/{id:\\d+}")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<LeadRejectReasonResponse>> update(
            @PathVariable(name = "id") Long id,
            @RequestBody LeadRejectReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Sabab yangilandi", service.update(id, request)));
    }
}
