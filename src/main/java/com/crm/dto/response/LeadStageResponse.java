package com.crm.dto.response;

import com.crm.entity.enums.StageKind;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LeadStageResponse {
    private Long id;
    private UUID uuid;
    /** O'zgarmas texnik kalit — lidlar shu matnni saqlaydi. */
    private String code;
    private String nameUz;
    private String nameRu;
    private String nameEn;
    private String color;
    private Integer sortOrder;
    private StageKind kind;
    /** Toifa (V95): ACTIVE | WON | LOST | OTHER — rang va tartib {@code GET /api/enums/lead-stage-categories} da. */
    private com.crm.entity.enums.StageCategory category;
    /** Shu bosqichga o'tishda summa majburiymi. */
    private Boolean requiresAmount;
    /** Shu bosqichda lidda kamida bitta ochiq vazifa majburiymi (faqat OPEN bosqichda amal qiladi). */
    private Boolean requiresTask;
    private Boolean isActive;
    /** Kanban doskasida ustun sifatida ko'rinadimi (V103); false — faqat kanban/kanban-stats dan chiqadi. */
    private Boolean showOnBoard;
    /** Direktor dashboardi voronka qadami (director-dashboard §1.1). */
    private com.crm.entity.enums.FunnelStep funnelStep;
    /** CONVERTED va REJECTED o'chirilmaydi — frontend tugmani shunga qarab yashiradi. */
    private boolean deletable;
    /** Voronka (V101). */
    private Long pipelineId;
    private String pipelineCode;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
