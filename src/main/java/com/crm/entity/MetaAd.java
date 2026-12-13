package com.crm.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Meta reklamasi nomlari keshi (V98): bir xil reklama har lidda Graph'dan qayta so'ralmaydi.
 * {@code namesStatus} / {@code thumbnailStatus} — oxirgi urinish ({@code OK}, {@code NO_PERMISSION}, {@code NOT_FOUND},
 * {@code ERROR}); ruxsat yo'q bo'lsa {@code *CheckedAt} dan keyin {@code meta.attribution-negative-cache-hours}
 * davomida qayta so'ralmaydi.
 */
@Entity
@Table(name = "meta_ads", indexes = {
    @Index(name = "idx_meta_ads_campaign", columnList = "campaign_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MetaAd {

    public static final String OK = "OK";
    public static final String NO_PERMISSION = "NO_PERMISSION";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String ERROR = "ERROR";

    @Id
    @Column(name = "ad_id", length = 64)
    private String adId;

    @Column(name = "ad_name", length = 255)
    private String adName;

    @Column(name = "adset_id", length = 64)
    private String adsetId;

    @Column(name = "adset_name", length = 255)
    private String adsetName;

    @Column(name = "campaign_id", length = 64)
    private String campaignId;

    @Column(name = "campaign_name", length = 255)
    private String campaignName;

    @Column(name = "thumbnail_url", length = 2000)
    private String thumbnailUrl;

    @Column(name = "names_status", length = 20)
    private String namesStatus;

    @Column(name = "names_checked_at")
    private LocalDateTime namesCheckedAt;

    @Column(name = "thumbnail_status", length = 20)
    private String thumbnailStatus;

    @Column(name = "thumbnail_checked_at")
    private LocalDateTime thumbnailCheckedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public boolean hasNames() {
        return adName != null && !adName.isBlank();
    }

    @PrePersist
    @PreUpdate
    protected void touch() {
        updatedAt = LocalDateTime.now();
    }
}
