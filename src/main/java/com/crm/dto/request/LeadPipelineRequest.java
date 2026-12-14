package com.crm.dto.request;

import lombok.Data;

import java.util.List;

/**
 * {@code POST /api/lead-pipelines} (yaratish: {@code code}, nomlar majburiy) va {@code PUT /api/lead-pipelines/{id}}
 * (qisman: null — o'zgarmaydi; {@code code} tahrirlanmaydi). Validatsiya servisda — {@code leadPipeline.*} kodlari.
 */
@Data
public class LeadPipelineRequest {

    /** {@code A-Z, 0-9, _}, 2–50 belgi, noyob; faqat yaratishda. */
    private String code;
    private String nameUz;
    private String nameRu;
    private String nameEn;
    private Integer sortOrder;
    /** true — shu voronka default bo'ladi (oldingisi bayroqni yo'qotadi); false yuborib default'ni olib bo'lmaydi. */
    private Boolean isDefault;
    private Boolean active;
    /** false — lidlar sotuv analitikasi / KPI / dashboard / reklama-UTM hisobotlariga kirmaydi. */
    private Boolean countsInSales;
    /** Ko'radigan rollar: SUPER_ADMIN, ADMIN, SALES_HEAD, SALES_MANAGER (SUPER_ADMIN har doim ko'radi). */
    private List<String> visibleRoles;
}
