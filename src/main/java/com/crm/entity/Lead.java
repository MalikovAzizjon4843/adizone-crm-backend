package com.crm.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "leads")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Lead {

    /** Seed birinchi bosqichga shu kodni beradi. */
    public static final String DEFAULT_STATUS = "NEW";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @UuidGenerator
    @Column(unique = true, nullable = false, updatable = false)
    private UUID uuid;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    /**
     * Hech qachon null bo'lmaydi. Import tanib bo'lmagan qiymatni ham
     * xom holicha saqlaydi (keyin qo'lda tuzatiladi), shuning uchun
     * uzunlik 20 emas, 50.
     */
    @Column(nullable = false, length = 50)
    private String phone;

    @Column(name = "parent_phone", length = 32)
    private String parentPhone;

    @Column(length = 255)
    private String address;

    @Column(length = 100)
    private String course;

    @Column(length = 20)
    private String format;

    /**
     * Bosqich kodi — {@code lead_stages.code} ga mos keladi.
     *
     * <p>Enum EMAS: bosqichlar endi bazada va buyurtmachi ularni o'zi
     * qo'shadi. Tekshiruv {@code LeadStageService} keshida, ustun esa
     * avvalgidek matn — migratsiya kerak emas.
     */
    @Column(name = "status", length = 50, nullable = false)
    @Builder.Default
    private String status = DEFAULT_STATUS;

    @Column(length = 30)
    @Builder.Default
    private String source = "WEBSITE";

    /**
     * Kutilayotgan to'lov summasi. Nullable: bosqich talab qilmasa
     * so'ralmaydi va lid butun umri davomida summasiz qolishi mumkin.
     *
     * <p>Bir marta yozilgach, keyingi bosqichlarda O'CHIRILMAYDI — tarixiy
     * qiymat sifatida qoladi va kanban yig'indisida sanaladi.
     */
    @Column(name = "amount", precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column
    @Builder.Default
    private Boolean converted = false;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "student_id")
    private Student student;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_user_id")
    private User assignedUser;

    @Column(name = "assigned_at")
    private LocalDateTime assignedAt;

    /**
     * Ommaviy import partiyasining belgisi. Qo'lda yaratilgan lidlarda null.
     * Noto'g'ri import qilinganda shu belgi bo'yicha butun partiya
     * o'chiriladi ({@code DELETE /api/leads/import/{batch}}).
     */
    @Column(name = "import_batch", length = 50)
    private String importBatch;

    /**
     * Meta Lead Ads dagi {@code leadgen_id}. Qo'lda yaratilgan lidlarda null.
     *
     * <p><b>UNIQUE — idempotentlikning ikkinchi qatlami.</b> Meta bir xil
     * lidni webhook orqali ham, backfill orqali ham berishi mumkin; bazadagi
     * indeks ikkinchi nusxani rad etadi va lid ikki marta tug'ilmaydi.
     */
    @Column(name = "meta_leadgen_id", unique = true, length = 64)
    private String metaLeadgenId;

    @Column(name = "meta_form_id", length = 64)
    private String metaFormId;

    /**
     * Meta bergan xom JSON ({@code field_data} bilan birga butun lid
     * obyekti). Mapping xato bo'lsa lid yo'qolmaydi — javob shu yerda
     * turadi va uni qo'lda o'qib olish mumkin.
     */
    @Column(name = "meta_raw_json", columnDefinition = "TEXT")
    private String metaRawJson;

    // ── Reklama atributsiyasi (V98, MetaAdAttributionService) ──
    /** Lid kelgan reklama (Graph {@code ad_id}; webhook'da {@code adgroup_id}). */
    @Column(name = "meta_ad_id", length = 64)
    private String metaAdId;

    /** Reklama nomi — {@code ads_read} bo'lsa; aks holda null (keyin backfill). */
    @Column(name = "meta_ad_name", length = 255)
    private String metaAdName;

    @Column(name = "meta_adset_id", length = 64)
    private String metaAdsetId;

    @Column(name = "meta_adset_name", length = 255)
    private String metaAdsetName;

    @Column(name = "meta_campaign_id", length = 64)
    private String metaCampaignId;

    @Column(name = "meta_campaign_name", length = 255)
    private String metaCampaignName;

    /** {@code fb} / {@code ig} / ... — Graph {@code platform}. */
    @Column(name = "meta_platform", length = 20)
    private String metaPlatform;

    /** Organik (reklamasiz) lid — Graph {@code is_organic}. */
    @Column(name = "meta_is_organic")
    private Boolean metaIsOrganic;

    /** FULL | IDS_ONLY | NOT_FOUND | ERROR; null — hali urinilmagan. */
    @Column(name = "meta_attribution_status", length = 20)
    private String metaAttributionStatus;

    @Column(name = "meta_attributed_at")
    private LocalDateTime metaAttributedAt;

    // ── Sayt UTM atributsiyasi (V101, POST /api/leads/public) — boshqa kanallarda null ──
    @Column(name = "utm_source", length = 255)
    private String utmSource;

    @Column(name = "utm_medium", length = 255)
    private String utmMedium;

    @Column(name = "utm_campaign", length = 255)
    private String utmCampaign;

    /** Kreativ nomi ({@code utm_links.utm_content}). */
    @Column(name = "utm_content", length = 255)
    private String utmContent;

    @Column(name = "utm_term", length = 255)
    private String utmTerm;

    /** {@code fbclid} / {@code gclid} / {@code yclid} ... — reklama tizimi klik identifikatori. */
    @Column(name = "click_id", length = 255)
    private String clickId;

    @Column(name = "landing_url", length = 2048)
    private String landingUrl;

    @Column(name = "referrer", length = 2048)
    private String referrer;

    /** Tashrifchi saytga BIRINCHI kirgan vaqt (sayt cookie / localStorage dan), Toshkent vaqti. */
    @Column(name = "first_seen_at")
    private LocalDateTime firstSeenAt;

    // ── Direktor dashboardi voronkasi (director-dashboard §1.1, G2): birinchi kirish, write-once ──
    @Column(name = "contacted_at")
    private LocalDateTime contactedAt;

    @Column(name = "visited_at")
    private LocalDateTime visitedAt;

    @Column(name = "converted_at")
    private LocalDateTime convertedAt;

    /**
     * BIRINCHI rad etilish vaqti (director dashboard, write-once — {@code LeadFunnelTracker.onStageEntered}).
     * Qayta rad etishda o'zgarmaydi; oxirgi rad etish vaqti — {@code lead_status_history.changed_at}.
     */
    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    /**
     * Joriy rad etish sababi (V95). Faqat REJECTED bosqichida to'ldiriladi; bosqichdan chiqarilganda tozalanadi —
     * sabab {@code lead_status_history} da qoladi. FK ON DELETE SET NULL emas: sabab o'chirilmaydi, nofaol qilinadi.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reject_reason_id", foreignKey = @ForeignKey(name = "fk_leads_reject_reason"))
    private LeadRejectReason rejectReason;

    /** Rad etish izohi (V95) — sabab {@code requiresComment} bo'lsa majburiy, ≤ 2000 belgi. */
    @Column(name = "reject_comment", columnDefinition = "TEXT")
    private String rejectComment;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (status == null) {
            status = DEFAULT_STATUS;
        }
        if (source == null) {
            source = "WEBSITE";
        }
        // format: standart YO'Q (buyurtmachi 16.10.2026) — Meta / sayt lidida aniqlanmasa null ("aniqlanmagan").
        // Qo'lda (createLeadByStaff) va importda format servisning o'zida aniq qo'yiladi.
        if (converted == null) {
            converted = false;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
