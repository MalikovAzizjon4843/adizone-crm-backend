package com.crm.controller;

import com.crm.dto.response.ApiResponse;
import com.crm.dto.response.MetaAdDtos;
import com.crm.service.MetaAdAttributionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Meta reklama atributsiyasi (V98) — faqat SUPER_ADMIN. Token / sir javobga ham, logga ham tushmaydi.
 */
@RestController
@RequestMapping(value = "/api/admin/meta")
@RequiredArgsConstructor
@PreAuthorize(value = "hasRole('SUPER_ADMIN')")
public class MetaAttributionController {

    private final MetaAdAttributionService attributionService;

    /**
     * Mavjud Meta lidlari uchun reklama atributlari Graph'dan. {@code dryRun=true} (standart) — Graph o'qiladi, bazaga
     * hech narsa yozilmaydi. {@code onlyMissing=true} (standart) — FULL / NOT_FOUND bo'lmaganlar. {@code limit} —
     * bir chaqiruvda ko'pi bilan (standart {@code meta.attribution-backfill-limit}); qolgani keyingi chaqiruvda.
     */
    @PostMapping(value = "/backfill-ad-attribution")
    public ResponseEntity<ApiResponse<MetaAdDtos.BackfillReport>> backfill(
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @RequestParam(name = "onlyMissing", defaultValue = "true") boolean onlyMissing,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return ResponseEntity.ok(ApiResponse.success(attributionService.backfill(dryRun, onlyMissing, limit)));
    }

    /** System User tokenining ruxsatlari ({@code GET /me/permissions}) va integratsiyaga keraklilari bilan solishtirish. */
    @GetMapping(value = "/permissions")
    public ResponseEntity<ApiResponse<MetaAdDtos.Permissions>> permissions() {
        return ResponseEntity.ok(ApiResponse.success(attributionService.permissions()));
    }
}
