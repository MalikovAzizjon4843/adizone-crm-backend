package com.crm.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Bosqich yaratish va tahrirlash uchun yagona shakl.
 *
 * <p>{@code code} ataylab YO'Q: yaratishda {@code nameUz} dan avtomatik
 * hosil qilinadi, tahrirlashda esa umuman o'zgarmaydi — bazadagi lidlar
 * o'sha matnni saqlaydi.
 *
 * <p>{@code kind} ham ataylab yo'q: yangi bosqich doim OPEN bo'ladi va
 * mavjud bosqichning turi o'zgartirilmaydi. Aks holda ikkita CONVERTED
 * bosqich paydo bo'lib, konvert oqimi qaysi biriga tushishini bilmay
 * qolardi.
 */
@Data
public class LeadStageRequest {

    @NotBlank(message = "{leadStage.nameUz.required}")
    private String nameUz;

    @NotBlank(message = "{leadStage.nameRu.required}")
    private String nameRu;

    @NotBlank(message = "{leadStage.nameEn.required}")
    private String nameEn;

    /** secondary | info | warning | success | danger */
    @NotBlank(message = "{leadStage.color.required}")
    private String color;

    /**
     * Shu bosqichga o'tishda summa majburiymi. Berilmasa mavjud qiymat
     * saqlanadi (yaratishda — {@code false}).
     */
    private Boolean requiresAmount;

    /**
     * Shu bosqichda lidda kamida bitta ochiq vazifa majburiymi (faqat OPEN bosqichlar).
     * Berilmasa mavjud qiymat saqlanadi (yaratishda — {@code false}).
     */
    private Boolean requiresTask;

    /** Berilmasa yangi bosqich ro'yxat oxiriga qo'yiladi. */
    private Integer sortOrder;

    private Boolean isActive;

    /**
     * Kanban doskasida ko'rinadimi (V103). Yaratishda null — {@code true}; tahrirda null — o'zgarmaydi. Tizim
     * bosqichlarida ham (CONVERTED_*, REJECTED, HR_*) o'zgartiriladi — faqat ko'rinish, kind/category emas.
     */
    private Boolean showOnBoard;

    /**
     * Toifa (V95): ACTIVE | WON | OTHER (LOST faqat rad etish bosqichida — u o'zgarmaydi). Null — yaratishda ACTIVE,
     * tahrirda o'zgarmaydi. CONVERTED/REJECTED bosqichida boshqa qiymat — 400 {@code leadStage.category.invalid}.
     */
    private com.crm.entity.enums.StageCategory category;

    /** Direktor dashboardi voronka qadami (NONE / CONTACTED / VISITED); null — o'zgarmaydi. */
    private com.crm.entity.enums.FunnelStep funnelStep;

    /**
     * Voronka (V101, {@code lead_pipelines.id}). Yaratishda null — default voronka; tahrirda null — o'zgarmaydi.
     * Boshqa voronkaga faqat lidsiz, OPEN bosqich ko'chadi (400 {@code leadStage.pipeline.hasLeads} /
     * {@code leadStage.pipeline.systemStage}).
     */
    private Long pipelineId;
}
