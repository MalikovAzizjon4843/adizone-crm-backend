package com.crm.controller;

import com.crm.dto.request.LeadPipelineRequest;
import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.LeadPipelineResponse;
import com.crm.service.LeadPipelineService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Lid voronkalari (V101). O'qish — lid rollari (rolga ko'rinadiganlari, {@code visible_roles}); yozish — SA, ADMIN.
 * Bosqichlar — {@code /api/lead-stages?pipelineId=}; lidni boshqa voronkaga ko'chirish — {@code PATCH
 * /api/leads/{id}/status} (yoki {@code POST /api/leads/bulk-status}) boshqa voronka bosqichi bilan.
 */
@RestController
@RequestMapping(value = "/api/lead-pipelines")
@RequiredArgsConstructor
@PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER')")
public class LeadPipelineController {

    private final LeadPipelineService service;

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','SALES_MANAGER','TARGETOLOG')")
    @GetMapping
    public ResponseEntity<ApiResponse<List<LeadPipelineResponse>>> list(
            @RequestParam(name = "all", required = false, defaultValue = "false") boolean all) {
        return ResponseEntity.ok(ApiResponse.success(service.list(all)));
    }

    @PostMapping
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<LeadPipelineResponse>> create(@RequestBody LeadPipelineRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success("Voronka yaratildi", service.create(request)));
    }

    @PutMapping(value = "/{id:\\d+}")
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN')")
    public ResponseEntity<ApiResponse<LeadPipelineResponse>> update(
            @PathVariable(name = "id") Long id, @RequestBody LeadPipelineRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Voronka yangilandi", service.update(id, request)));
    }
}
