package com.crm.dto.request;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Lidlar filtri — {@code GET /api/leads}, {@code /kanban-stats}, {@code /export} uchun BIR XIL obyekt (query
 * parametrlardan, {@code @ModelAttribute}). Doira ({@code LeadScope}) har doim ustidan qo'shiladi.
 *
 * <p>Ko'p qiymatli parametrlar takrorlanuvchi: {@code ?stages=NEW&stages=CONTACTED}; vergul bilan ham bo'ladi
 * ({@code ?stages=NEW,CONTACTED}). Bitta parametr ichidagi qiymatlar — YOKI, turli parametrlar — VA.
 *
 * <p>Hamma maydon {@code String}: qiymatlar {@code LeadFilterSpecBuilder} da tekshiriladi va noto'g'risi
 * 400 {@code lead.filter.invalid} beradi (Spring binding xatosi o'rniga aniq kod).
 *
 * <p><b>Eski parametrlar</b> ({@code status, search, assignedUserId, unassigned, fromDate, toDate, source, stageId},
 * eksportda {@code operatorId}) avvalgi semantikada ishlaydi.
 */
@Data
public class LeadFilter {

    // ── Yangi (V95) ─────────────────────────────────────────────────────
    /** Bosqich kodlari. Kanbanda berilsa faqat shu ustunlar qaytadi. */
    private List<String> stages = new ArrayList<>();
    /** ACTIVE | WON | LOST | OTHER — bosqich toifasi. */
    private List<String> categories = new ArrayList<>();
    /** Manba kodlari (registrsiz). */
    private List<String> sources = new ArrayList<>();
    /** Mas'ul xodim id lari va/yoki {@code unassigned} (biriktirilmagan). */
    private List<String> assignees = new ArrayList<>();
    /** Yaratgan xodim id lari. */
    private List<String> createdBy = new ArrayList<>();
    /** Yaratilgan sana oralig'i (yyyy-MM-dd, ikkala chet ham kiradi). */
    private String createdFrom;
    private String createdTo;
    /** ANY | NONE | OVERDUE | TODAY | TOMORROW | THIS_WEEK — OCHIQ vazifalar bo'yicha. */
    private String tasks;
    /** Summa oralig'i (ikkala chet ham kiradi); berilsa summasiz lidlar chiqmaydi. */
    private String amountMin;
    private String amountMax;
    /** Telefonning qismi (lid yoki ota-ona telefoni); faqat raqamlar solishtiriladi. */
    private String phone;
    /** Ism qismi (registrsiz). */
    private String name;
    /** O'qish formati (ONLINE / OFFLINE ...) va/yoki {@code none} — aniqlanmagan. */
    private List<String> format = new ArrayList<>();
    /** Rad etish sababi id lari va/yoki {@code none} — sababsiz rad etilganlar. Faqat REJECTED bosqichidagi lidlar. */
    private List<String> rejectReasons = new ArrayList<>();
    /** Meta reklama {@code ad_id} lari va/yoki {@code none} — reklamasiz (organik / qo'lda / noma'lum). V98. */
    private List<String> ads = new ArrayList<>();
    /** Meta kampaniya {@code campaign_id} lari va/yoki {@code none}. V98. */
    private List<String> campaigns = new ArrayList<>();

    // ── V101 ────────────────────────────────────────────────────────────
    /**
     * Voronka: id yoki kod ({@code SALES}, {@code HR}). Berilmasa — DEFAULT voronka (kanban, ro'yxat, hisoblagichlar,
     * eksport). {@code all} — doiradagi barcha voronkalar. Rolga ko'rinmaydigan voronka — 404 {@code leadPipeline.notFound}.
     */
    private String pipelineId;
    /** Sayt UTM qiymatlari (aynan) va/yoki {@code none} — UTM siz. */
    private List<String> utmSource = new ArrayList<>();
    private List<String> utmCampaign = new ArrayList<>();
    /** {@code utm_content} — kreativ nomi. */
    private List<String> utmContent = new ArrayList<>();

    // ── Eski (o'zgarishsiz) ─────────────────────────────────────────────
    private String status;
    private String search;
    private Long assignedUserId;
    private Boolean unassigned;
    private String fromDate;
    private String toDate;
    private String source;
    private List<String> stageId = new ArrayList<>();
    /** Faqat eksport: {@code assignedUserId} bilan bir xil (eski nom). */
    private Long operatorId;

    /** Eski parametrlardan (servisning eski overload'lari uchun). */
    public static LeadFilter legacy(String status, String search, Long assignedUserId, Boolean unassigned,
                                    String fromDate, String toDate, String source, List<Long> stageIds) {
        LeadFilter f = new LeadFilter();
        f.setStatus(status);
        f.setSearch(search);
        f.setAssignedUserId(assignedUserId);
        f.setUnassigned(unassigned);
        f.setFromDate(fromDate);
        f.setToDate(toDate);
        f.setSource(source);
        if (stageIds != null) {
            stageIds.stream().filter(java.util.Objects::nonNull).forEach(id -> f.getStageId().add(String.valueOf(id)));
        }
        return f;
    }
}
