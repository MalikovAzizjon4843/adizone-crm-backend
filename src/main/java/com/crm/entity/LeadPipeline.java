package com.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.LocalDateTime;

/**
 * Lid voronkasi (V101): "Sotuv" (SALES, default) va "Vakansiya" (HR) kabi alohida kanbanlar.
 *
 * <p><b>Lidning voronkasi uning bosqichidan aniqlanadi</b> ({@code leads.status → lead_stages.code →
 * lead_stages.pipeline_id}) — {@code leads} da alohida ustun yo'q, shuning uchun nomuvofiqlik ham bo'lishi mumkin
 * emas. Boshqa voronkaga ko'chirish = shu voronka bosqichiga o'tkazish ({@code PATCH /api/leads/{id}/status}).
 *
 * <p>{@code countsInSales = false} voronka lidlari sotuv analitikasi, konversiya, sotuv KPI, direktor dashboardi,
 * manbalar va reklama/UTM hisobotlariga KIRMAYDI.
 *
 * <p>{@code visibleRoles} — vergulli rollar ro'yxati ({@code SUPER_ADMIN,ADMIN,SALES_HEAD}). SUPER_ADMIN har doim
 * ko'radi. SALES_MANAGER ko'rsa ham baribir faqat o'ziga biriktirilgan lidlarni ({@code LeadScope}).
 */
@Entity
@Table(name = "lead_pipelines")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeadPipeline {

    public static final String SALES = "SALES";
    public static final String HR = "HR";
    public static final String DEFAULT_VISIBLE_ROLES = "SUPER_ADMIN,ADMIN,SALES_HEAD,SALES_MANAGER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /** Texnik kalit — o'zgarmaydi. */
    @Column(name = "code", nullable = false, length = 50, updatable = false)
    private String code;

    @Column(name = "name_uz", nullable = false, length = 100)
    private String nameUz;

    @Column(name = "name_ru", nullable = false, length = 100)
    private String nameRu;

    @Column(name = "name_en", nullable = false, length = 100)
    private String nameEn;

    @Column(name = "sort_order", nullable = false)
    @ColumnDefault(value = "0")
    @Builder.Default
    private Integer sortOrder = 0;

    @Column(name = "is_default", nullable = false)
    @ColumnDefault(value = "false")
    @Builder.Default
    private Boolean isDefault = false;

    @Column(name = "active", nullable = false)
    @ColumnDefault(value = "true")
    @Builder.Default
    private Boolean active = true;

    @Column(name = "counts_in_sales", nullable = false)
    @ColumnDefault(value = "true")
    @Builder.Default
    private Boolean countsInSales = true;

    @Column(name = "visible_roles", nullable = false, length = 255)
    @Builder.Default
    private String visibleRoles = DEFAULT_VISIBLE_ROLES;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (sortOrder == null) {
            sortOrder = 0;
        }
        if (isDefault == null) {
            isDefault = false;
        }
        if (active == null) {
            active = true;
        }
        if (countsInSales == null) {
            countsInSales = true;
        }
        if (visibleRoles == null || visibleRoles.isBlank()) {
            visibleRoles = DEFAULT_VISIBLE_ROLES;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
