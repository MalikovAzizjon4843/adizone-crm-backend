package com.crm.entity.enums;

import java.util.Locale;

/**
 * Bosqich toifasi (V95) — kanban va hisobotlardagi "faol / yutilgan / yo'qotilgan" kesimi.
 *
 * <p>{@link StageKind} dan farqi: {@code kind} — kod tayanadigan tizim roli (konvert / rad etish oqimi),
 * {@code category} — biznes tasnifi, admin sozlaydi. Qoidalar ({@code LeadStageService} va
 * {@code ck_lead_stages_category_kind}):
 * <ul>
 *   <li>{@code kind = CONVERTED} → doim {@link #WON};</li>
 *   <li>{@code kind = REJECTED} → doim {@link #LOST};</li>
 *   <li>{@link #LOST} — faqat {@code kind = REJECTED} (rad etish sababi majburiyligi shu turga bog'langan).</li>
 * </ul>
 *
 * <p>{@code color} — frontend {@code LEAD_STATUS_COLOR} palitrasidan, {@code sortOrder} — ro'yxat tartibi
 * ({@code GET /api/enums/lead-stage-categories}).
 */
public enum StageCategory {

    /** Ish davom etmoqda. Yangi OPEN bosqich standart shunday. */
    ACTIVE("info", 1),
    /** Muvaffaqiyat: to'lagan yoki o'quvchiga aylangan. */
    WON("success", 2),
    /** Yo'qotilgan: rad etilgan. */
    LOST("danger", 3),
    /** Na faol, na natija (masalan "Vakansiya"). */
    OTHER("secondary", 4);

    private final String color;
    private final int sortOrder;

    StageCategory(String color, int sortOrder) {
        this.color = color;
        this.sortOrder = sortOrder;
    }

    public String getColor() {
        return color;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    /** {@code messages*.properties} kaliti — nom joriy tilda. */
    public String messageKey() {
        return "leadStage.category." + name();
    }

    /** Tanilmasa null (registrsiz). */
    public static StageCategory parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Tur uchun standart toifa: CONVERTED → WON, REJECTED → LOST, OPEN → ACTIVE. */
    public static StageCategory defaultFor(StageKind kind) {
        if (kind == StageKind.CONVERTED) {
            return WON;
        }
        if (kind == StageKind.REJECTED) {
            return LOST;
        }
        return ACTIVE;
    }

    /** Shu tur uchun toifa ruxsat etilganmi. */
    public boolean allowedFor(StageKind kind) {
        if (kind == StageKind.CONVERTED) {
            return this == WON;
        }
        if (kind == StageKind.REJECTED) {
            return this == LOST;
        }
        return this != LOST;
    }
}
