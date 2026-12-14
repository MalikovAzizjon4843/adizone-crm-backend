package com.crm.dto.response;

import com.crm.entity.enums.StageCategory;
import com.crm.entity.enums.StageKind;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * {@code GET /api/lead-pipelines} qatori (V101): voronka, uning bosqichlari va lid sonlari — joriy foydalanuvchi
 * doirasida ({@code LeadScope}: SALES_MANAGER — faqat o'z lidlari).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LeadPipelineResponse {
    private Long id;
    private String code;
    private String name;
    private String nameUz;
    private String nameRu;
    private String nameEn;
    private Integer sortOrder;
    private Boolean isDefault;
    private Boolean active;
    private Boolean countsInSales;
    private List<String> visibleRoles;
    /** Doiradagi lidlar soni (barcha bosqichlar). */
    private long leads;
    private List<Stage> stages;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Stage {
        private Long id;
        private String code;
        private String name;
        private String color;
        private Integer sortOrder;
        private StageKind kind;
        private StageCategory category;
        private Boolean isActive;
        private Boolean requiresTask;
        /** Kanban doskasida ko'rinadimi (V103). */
        private Boolean showOnBoard;
        private long leads;
    }
}
