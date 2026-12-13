package com.crm.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Meta reklama atributsiyasi (V98): backfill hisoboti, ruxsatlar, filtr variantlari, reklama bo'yicha analitika. */
public final class MetaAdDtos {

    private MetaAdDtos() {
    }

    /**
     * Backfill'dagi bitta lid. {@code outcome}: {@code UPDATED} (nomlar bilan), {@code IDS_ONLY} (ruxsat yo'q — faqat
     * ID lar), {@code NOT_FOUND}, {@code ERROR}.
     */
    public record BackfillRow(Long leadId, String leadgenId, String outcome, String adId, String adName,
                              String campaignName, String message) {
    }

    /**
     * {@code POST /api/admin/meta/backfill-ad-attribution}. {@code updated} — nomlar bilan to'liq; {@code noPermission}
     * — faqat ID lar (ads_read yo'q); {@code notFound} — Graph'da lid yo'q (faqat xom JSON dagi ID lar);
     * {@code stoppedByRateLimit} — chegara qayta urinishlardan keyin ham tugamadi, {@code remaining} lid keyingi
     * chaqiruvga qoldi. {@code dryRun} — Graph o'qiladi, bazaga (lid va kesh) hech narsa yozilmaydi.
     */
    public record BackfillReport(boolean dryRun, boolean onlyMissing, int candidates, int processed, int updated,
                                 int noPermission, int notFound, int errors, int graphCalls, int cacheHits,
                                 boolean stoppedByRateLimit, int remaining, List<BackfillRow> rows) {
    }

    /** Bitta ruxsat: {@code status} — {@code granted} / {@code declined} / {@code missing}. */
    public record Permission(String permission, String status, boolean required, String purpose) {
    }

    /**
     * {@code GET /api/admin/meta/permissions} — System User tokenining ruxsatlari ({@code /me/permissions}).
     * {@code checked = false} — Graph'ga bora olmadi ({@code error}).
     */
    public record Permissions(boolean checked, String error, List<Permission> permissions,
                              boolean canReadLeads, boolean canReadAdNames) {
    }

    /** Filtr varianti: reklama. */
    public record AdOption(String adId, String adName, String adsetId, String adsetName, String campaignId,
                           String campaignName, String thumbnailUrl, long leads) {
    }

    /** Filtr varianti: kampaniya. */
    public record CampaignOption(String campaignId, String campaignName, long leads) {
    }

    /** {@code GET /api/leads/ad-options}. {@code withoutAd} — Meta lidlari reklamasiz (organik / noma'lum). */
    public record AdOptions(List<AdOption> ads, List<CampaignOption> campaigns, long withoutAd) {
    }

    /**
     * {@code GET /api/analytics/leads-by-ad} qatori. {@code key} — {@code ad_id} yoki {@code NONE} (reklamasiz).
     * {@code converted} — o'quvchiga aylangan, {@code paid} — kamida bitta to'lov qilgan; foizlar — lidlarga nisbatan.
     */
    public record AdRow(String key, String adName, String adsetName, String campaignId, String campaignName,
                        String thumbnailUrl, long leads, long converted, long paid, BigDecimal revenue,
                        BigDecimal conversionPercent, BigDecimal paidPercent) {
    }

    public record AdReport(LocalDate from, LocalDate to, AdRow total, List<AdRow> rows) {
    }
}
