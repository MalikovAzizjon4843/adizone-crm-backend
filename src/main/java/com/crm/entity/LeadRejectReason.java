package com.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

/**
 * Lidni rad etish sababi (V95) — spravochnik, {@code GET/POST/PATCH /api/leads/reject-reasons}.
 *
 * <p><b>Haqiqiy DELETE YO'Q:</b> {@code leads.reject_reason_id} va {@code lead_status_history.reject_reason_id}
 * FK orqali bog'langan (ON DELETE SET NULL emas) — sabab faqat {@code isActive = false} qilinadi, tarixda nomi
 * saqlanib qoladi. Nofaol sababni yangi rad etishda tanlab bo'lmaydi.
 *
 * <p>{@code requiresComment} — shu sabab tanlansa izoh ({@code leads.reject_comment}) majburiy
 * (masalan "Lokatsiya to'g'ri kelmadi").
 */
@Entity
@Table(name = "lead_reject_reasons", indexes = {
    @Index(name = "idx_lead_reject_reasons_sort", columnList = "sort_order, id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeadRejectReason {

    public static final int NAME_MAX = 150;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = NAME_MAX)
    private String name;

    @Column(name = "requires_comment", nullable = false)
    @ColumnDefault(value = "false")
    @Builder.Default
    private Boolean requiresComment = false;

    @Column(name = "sort_order", nullable = false)
    @ColumnDefault(value = "0")
    @Builder.Default
    private Integer sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    @ColumnDefault(value = "true")
    @Builder.Default
    private Boolean isActive = true;

    /** Voronka (V101, {@code lead_pipelines.id}); NULL — barcha voronkalar uchun. */
    @Column(name = "pipeline_id")
    private Long pipelineId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (requiresComment == null) {
            requiresComment = false;
        }
        if (sortOrder == null) {
            sortOrder = 0;
        }
        if (isActive == null) {
            isActive = true;
        }
    }
}
