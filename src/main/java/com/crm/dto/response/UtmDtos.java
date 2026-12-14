package com.crm.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** Sayt UTM atributsiyasi DTO lari (V101). */
public final class UtmDtos {

    private UtmDtos() {
    }

    /**
     * {@code POST /api/utm-links} (yaratish: {@code name, baseUrl, utmSource, utmMedium, utmCampaign} majburiy) va
     * {@code PATCH /api/utm-links/{id}} (qisman: null — o'zgarmaydi, bo'sh matn — {@code utmContent}/{@code utmTerm}
     * ni tozalaydi; {@code archived} — arxivlash / qaytarish).
     */
    public record UtmLinkRequest(String name, String baseUrl, String utmSource, String utmMedium, String utmCampaign,
                                 String utmContent, String utmTerm, Boolean archived) {
    }

    /**
     * {@code url} — tayyor havola (to'g'ri kodlangan); {@code leads} — shu UTM to'plami bilan kelgan lidlar (barcha
     * voronkalar); {@code leadsSales} / {@code leadsHr} (V102) — ulardan "Sotuv" (SALES) va "Vakansiya" (HR)
     * voronkalaridagilari (lid bosqichi bo'yicha; boshqa voronkalar lidlari faqat {@code leads} da).
     */
    public record UtmLinkResponse(Long id, String name, String baseUrl, String utmSource, String utmMedium,
                                  String utmCampaign, String utmContent, String utmTerm, String url, long leads,
                                  long leadsSales, long leadsHr, boolean archived, Long createdById,
                                  String createdByName, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    public record Option(String value, long leads) {
    }

    /** {@code GET /api/leads/utm-options}. {@code withoutUtm} — sayt lidlari UTM siz. */
    public record UtmOptions(List<Option> sources, List<Option> mediums, List<Option> campaigns,
                             List<Option> contents, long withoutUtm) {
    }

    /**
     * {@code GET /api/analytics/leads-by-utm} qatori. {@code key} — guruh qiymati yoki {@code NONE} (UTM siz sayt
     * lidlari); {@code source}/{@code campaign} — guruhdagi birinchi lidning qiymatlari (kontekst uchun).
     */
    public record UtmRow(String key, String source, String campaign, long leads, long converted, long paid,
                         BigDecimal revenue, BigDecimal conversionPercent, BigDecimal paidPercent) {
    }

    public record UtmReport(LocalDate from, LocalDate to, String groupBy, Long pipelineId, UtmRow total,
                            List<UtmRow> rows) {
    }
}
