package com.crm.controller;

import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.UtmDtos;
import com.crm.service.UtmLinkService;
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
 * Sayt uchun UTM havolalar (V101) — SA, ADMIN, SALES_HEAD (SecurityConfig da ham). {@code utmContent} — kreativ
 * nomi; javobda tayyor {@code url} va shu UTM bilan kelgan {@code leads} soni. HAQIQIY DELETE YO'Q —
 * {@code PATCH {archived: true}}.
 */
@RestController
@RequestMapping(value = "/api/utm-links")
@RequiredArgsConstructor
@PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD')")
public class UtmLinkController {

    private final UtmLinkService service;

    /** {@code archived}: berilmasa — hammasi; {@code false} — faollar; {@code true} — arxiv. */
    @GetMapping
    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','TARGETOLOG')")
    public ResponseEntity<ApiResponse<List<UtmDtos.UtmLinkResponse>>> list(
            @RequestParam(name = "archived", required = false) Boolean archived) {
        return ResponseEntity.ok(ApiResponse.success(service.list(archived)));
    }

    @PreAuthorize(value = "hasAnyRole('SUPER_ADMIN','ADMIN','SALES_HEAD','TARGETOLOG')")
    @GetMapping(value = "/{id:\\d+}")
    public ResponseEntity<ApiResponse<UtmDtos.UtmLinkResponse>> get(@PathVariable(name = "id") Long id) {
        return ResponseEntity.ok(ApiResponse.success(service.get(id)));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<UtmDtos.UtmLinkResponse>> create(@RequestBody UtmDtos.UtmLinkRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success("UTM havola yaratildi", service.create(request)));
    }

    @PatchMapping(value = "/{id:\\d+}")
    public ResponseEntity<ApiResponse<UtmDtos.UtmLinkResponse>> update(
            @PathVariable(name = "id") Long id, @RequestBody UtmDtos.UtmLinkRequest request) {
        return ResponseEntity.ok(ApiResponse.success("UTM havola yangilandi", service.update(id, request)));
    }
}
