package com.crm.dto.response;

import com.crm.entity.enums.MetaFormType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** Formalar ro'yxatidagi bitta qator. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MetaFormDto {

    private Long id;
    private String formId;
    private String pageId;
    private String name;

    /** Meta dagi holat: ACTIVE | ARCHIVED. */
    private String status;

    private String locale;
    private Integer leadsCount;

    private MetaFormType leadType;
    private String defaultStageCode;
    /** Voronka (V101): forma sozlamasi, null bo'lsa — default voronka id si. */
    private Long pipelineId;
    private String pipelineCode;
    /** true — voronka formada aniq tanlanmagan (default ishlatiladi). */
    private Boolean pipelineDefault;
    private String defaultStudyFormat;
    /** FORMAT savoli kalit so'zlari (vergul bilan) — sozlanmagan bo'lsa standart ro'yxat ko'rsatiladi. */
    private String formatOnlineKeywords;
    private String formatOfflineKeywords;
    /** true — ikkala ro'yxat ham standart (formada sozlanmagan). */
    private Boolean formatKeywordsDefault;
    private String defaultSource;
    private Boolean autoCreateTask;
    private String taskTimeQuestionKey;

    /** Bizning bayroq - Meta ning {@code status} i bilan aralashtirmang. */
    private Boolean active;

    private Instant syncedAt;

    private long questionsCount;

    /** {@code crmField} qo'yilmagan savollar - sozlash kerakligining belgisi. */
    private long unmappedQuestionsCount;
}
