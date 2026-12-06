package com.crm.calls;

import com.crm.dto.response.ApiResponse;
import com.crm.service.LeadAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Ilova relizlari (V94, docs/design/calls.md §7.5) — faqat SUPER_ADMIN. Yuklash 50 MB gacha
 * ({@code app.calls.apk-max-bytes}; nginx'da shu yo'l uchun {@code client_max_body_size 55m}).
 */
@RestController
@RequestMapping(value = "/api/calls/releases")
@RequiredArgsConstructor
public class CallReleaseController {

    private final CallReleaseService releaseService;
    private final LeadAccessService leadAccessService;

    /** Yangi reliz — darhol faol. {@code versionCode} mavjudlarining eng kattasidan katta bo'lishi shart (aks holda 409). */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ResponseEntity<ApiResponse<CallDtos.ReleaseItem>> upload(
            @RequestPart(name = "apk", required = false) MultipartFile apk,
            @RequestParam(name = "versionCode", required = false) Integer versionCode,
            @RequestParam(name = "versionName", required = false) String versionName,
            @RequestParam(name = "notes", required = false) String notes,
            @RequestParam(name = "minSupportedVersionCode", required = false) Integer minSupportedVersionCode) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(releaseService.upload(
            leadAccessService.getCurrentUserOrThrow(), apk, versionCode, versionName, notes, minSupportedVersionCode)));
    }

    @GetMapping
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ApiResponse<List<CallDtos.ReleaseItem>> list() {
        return ApiResponse.success(releaseService.list());
    }

    /** {@code {active?, minSupportedVersionCode?}} — berilmagan maydon o'zgarmaydi. */
    @PatchMapping(value = "/{id}")
    @PreAuthorize(value = "hasRole('SUPER_ADMIN')")
    public ApiResponse<CallDtos.ReleaseItem> update(@PathVariable(name = "id") Long id,
                                                    @RequestBody(required = false) CallDtos.ReleasePatchRequest request) {
        return ApiResponse.success(releaseService.update(id, request, leadAccessService.getCurrentUserOrThrow()));
    }
}
