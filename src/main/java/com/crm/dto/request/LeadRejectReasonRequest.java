package com.crm.dto.request;

import lombok.Data;

/**
 * {@code POST /api/leads/reject-reasons} (yaratish: {@code name} majburiy) va
 * {@code PATCH /api/leads/reject-reasons/{id}} (qisman: berilmagan maydon o'zgarmaydi).
 * Validatsiya servisda — aniq xato kodlari bilan ({@code leadRejectReason.*}).
 */
@Data
public class LeadRejectReasonRequest {
    /** 1–150 belgi, registrsiz noyob. */
    private String name;
    /** Shu sabab tanlansa izoh majburiymi. */
    private Boolean requiresComment;
    /** 0 va undan katta; yaratishda berilmasa — ro'yxat oxiri. */
    private Integer sortOrder;
    /** {@code false} — "o'chirish" (yangi rad etishda tanlanmaydi, tarixda qoladi). */
    private Boolean isActive;
    /**
     * Voronka (V101): sabab faqat shu voronka rad etish bosqichida tanlanadi; null — o'zgarmaydi (yaratishda — hamma
     * voronka). {@code clearPipeline: true} — "hamma voronka" ga qaytarish.
     */
    private Long pipelineId;
    private Boolean clearPipeline;
}
