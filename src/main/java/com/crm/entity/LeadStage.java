package com.crm.entity;

import com.crm.entity.converter.StageKindConverter;
import com.crm.entity.enums.StageKind;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.UuidGenerator;

import java.util.UUID;

/**
 * Lid voronkasining bosqichi. V101 dan voronkalar bir nechta ({@link LeadPipeline}: SALES, HR) — bosqich
 * {@code pipelineId} orqali bittasiga tegishli, kod esa GLOBAL unikal qoladi.
 *
 * <p><b>{@code code} o'zgarmas.</b> Yaratilgandan keyin hech qachon
 * tahrirlanmaydi: {@code leads.status}, {@code lead_status_history} va
 * {@code lead_comments.status_at_comment} aynan shu matnni saqlaydi.
 * Nomni o'zgartirish uchun {@code nameUz}/{@code nameRu}/{@code nameEn} bor.
 *
 * <p><b>{@code kind} — kod tayanadigan yagona belgi.</b> Konvert va rad
 * etish mantiqi bosqich nomiga emas, shu maydonga qaraydi.
 *
 * <p>{@code Lead.status}, {@code lead_status_history} va
 * {@code lead_comments.status_at_comment} shu {@code code} ni matn sifatida
 * saqlaydi — ular orasida JPA bog'lanishi yo'q, bog'lovchi faqat matn.
 */
@Entity
@Table(name = "lead_stages", indexes = {
    @Index(name = "idx_lead_stages_sort", columnList = "sort_order")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeadStage extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @UuidGenerator
    @Column(unique = true, nullable = false, updatable = false)
    private UUID uuid;

    /** Texnik kalit — yaratilgandan keyin o'zgarmaydi. */
    @Column(nullable = false, unique = true, length = 50, updatable = false)
    private String code;

    @Column(name = "name_uz", nullable = false, length = 100)
    private String nameUz;

    @Column(name = "name_ru", nullable = false, length = 100)
    private String nameRu;

    @Column(name = "name_en", nullable = false, length = 100)
    private String nameEn;

    /** secondary | info | warning | success | danger */
    @Column(nullable = false, length = 20)
    private String color;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    @Convert(converter = StageKindConverter.class)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private StageKind kind = StageKind.OPEN;

    /**
     * Shu bosqichga o'tishda summa MAJBURIY bo'ladimi.
     *
     * <p>Avval bu qoida kodda {@code Set.of("ONLINE_PAID", "OFFLINE_PAID")}
     * bo'lib turardi va buyurtmachi yangi to'lov bosqichi qo'shsa u ro'yxatga
     * tushmasdi. Endi bayroq bosqichning o'zida — sozlash sahifasidan
     * belgilanadi.
     *
     * <p>Shu bayroqli bosqichga o'tganda avtomatik "to'lov qabul qilindi"
     * izohi ham yoziladi.
     */
    @Column(name = "requires_amount", nullable = false)
    @Builder.Default
    private Boolean requiresAmount = false;

    /**
     * amoCRM qoidasi: shu bosqichdagi lidda kamida bitta OCHIQ vazifa bo'lishi shart (V79).
     *
     * <p>Faqat {@code kind = OPEN} bosqichlarda ma'noli — yakuniy bosqichlarda
     * {@code LeadStageService.requiresTask} false qaytaradi. Qoida amal paytida
     * tekshiriladi (bosqich o'zgarishi, vazifani bajarish/bekor qilish/o'chirish),
     * mavjud lidlar retroaktiv bloklanmaydi.
     *
     * <p>{@code @ColumnDefault}: {@code ddl-auto: update} ustunni migratsiyadan oldin
     * qo'shsa ham, to'la jadvalga NOT NULL ustun DEFAULT bilan qo'shilsin.
     */
    @Column(name = "requires_task", nullable = false)
    @ColumnDefault("false")
    @Builder.Default
    private Boolean requiresTask = false;

    /**
     * Toifa (V95): ACTIVE | WON | LOST | OTHER. CONVERTED → WON, REJECTED → LOST majburiy, LOST faqat REJECTED
     * ({@link com.crm.entity.enums.StageCategory#allowedFor}). {@code @ColumnDefault} — {@code ddl-auto: update}
     * ustunni migratsiyadan oldin qo'shsa ham to'la jadvalga NOT NULL bilan qo'shilsin.
     */
    @Enumerated(value = EnumType.STRING)
    @Column(name = "category", nullable = false, length = 20)
    @ColumnDefault(value = "'ACTIVE'")
    @Builder.Default
    private com.crm.entity.enums.StageCategory category = com.crm.entity.enums.StageCategory.ACTIVE;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    /**
     * Kanban doskasida ustun sifatida ko'rinadimi (V103). {@code false} — bosqich faqat kanban va
     * {@code /api/leads/kanban-stats} ustunlaridan chiqadi: ro'yxat, qidiruv, filtr, lid kartasi, analitika,
     * konversiya va bulk o'zgarmaydi, lidni shu bosqichga o'tkazish ham avvalgidek ishlaydi. Tizim bosqichlarida
     * ham (CONVERTED_*, REJECTED, HR_*) o'zgartiriladi — kind/category ga ta'sir qilmaydi.
     */
    @Column(name = "show_on_board", nullable = false)
    @ColumnDefault(value = "true")
    @Builder.Default
    private Boolean showOnBoard = true;

    /**
     * Voronka (V101, {@code lead_pipelines.id}). Bazada NOT NULL (migratsiya); JPA darajasida nullable — kesh
     * NULL ni default voronka deb o'qiydi. Kod global unikal qoladi: lidning voronkasi shu ustundan aniqlanadi.
     */
    @Column(name = "pipeline_id")
    private Long pipelineId;

    /** Direktor dashboardi voronkasi qadami (director-dashboard §1.1, G1) — sozlamalardan. */
    @Enumerated(EnumType.STRING)
    @Column(name = "funnel_step", nullable = false, length = 20)
    @Builder.Default
    private com.crm.entity.enums.FunnelStep funnelStep = com.crm.entity.enums.FunnelStep.NONE;

    @PrePersist
    protected void onCreate() {
        if (kind == null) {
            kind = StageKind.OPEN;
        }
        if (isActive == null) {
            isActive = true;
        }
        if (showOnBoard == null) {
            showOnBoard = true;
        }
        if (requiresTask == null) {
            requiresTask = false;
        }
        if (sortOrder == null) {
            sortOrder = 0;
        }
        if (funnelStep == null) {
            funnelStep = com.crm.entity.enums.FunnelStep.NONE;
        }
        // Builder standarti ACTIVE — tizim turida (CONVERTED/REJECTED) noto'g'ri toifa bazaga tushmasin
        if (category == null || !category.allowedFor(kind)) {
            category = com.crm.entity.enums.StageCategory.defaultFor(kind);
        }
    }
}
