package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadStage;
import com.crm.entity.MetaLeadForm;
import com.crm.entity.enums.MetaFormType;
import com.crm.entity.enums.StageCategory;
import com.crm.entity.enums.StageKind;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.repository.MetaLeadFormRepository;
import com.crm.service.LeadStageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V101 (voronkalar + UTM): faqat PostgreSQL ({@code -Dspring.profiles.active=pgtest}). Eski ko'rinish (voronkasiz
 * bosqichlar, voronkasiz vakansiya formalari) tiklanadi, skript ikki marta bajariladi — idempotentlik, seed, ko'chirish,
 * NOT NULL / FK / indekslar.
 */
class MigrationV101Test extends Phase5ItBase {

    private static final String SCRIPT = "db/migration/V101__lead_pipelines_utm.sql";
    private static final String OLD_VACANCY = "VAKANSIYA_OLD";
    private static final String OLD_SALES = "TEST_V101_OLD";

    @Autowired LeadStageRepository stageRepository;
    @Autowired LeadStageService leadStageService;
    @Autowired MetaLeadFormRepository formRepository;
    @Autowired LeadRepository leadRepository;

    @AfterEach
    void cleanup() {
        if (!isPostgres()) {
            return;
        }
        jdbc.update("DELETE FROM lead_stages WHERE code IN (?, ?)", OLD_VACANCY, OLD_SALES);
        jdbc.update("DELETE FROM meta_lead_forms WHERE form_id LIKE 'v101-%'");
        leadStageService.invalidate();
    }

    private void runScript() {
        jdbc.execute((ConnectionCallback<Void>) c -> {
            try {
                ScriptUtils.executeSqlScript(c, new EncodedResource(new ClassPathResource(SCRIPT)),
                    false, false, ScriptUtils.DEFAULT_COMMENT_PREFIX, ScriptUtils.EOF_STATEMENT_SEPARATOR,
                    ScriptUtils.DEFAULT_BLOCK_COMMENT_START_DELIMITER, ScriptUtils.DEFAULT_BLOCK_COMMENT_END_DELIMITER);
            } catch (RuntimeException e) {
                try (var st = c.createStatement()) {
                    st.execute("ROLLBACK");
                }
                throw e;
            }
            return null;
        });
    }

    private LeadStage stage(String code, int sort, StageCategory category) {
        return LeadStage.builder().code(code).nameUz(code).nameRu(code).nameEn(code).color("info").sortOrder(sort)
            .kind(StageKind.OPEN).category(category).isActive(true)
            .pipelineId(leadStageService.defaultPipelineId()).build();
    }

    private Long pipelineOf(String code) {
        return jdbc.queryForObject("SELECT pipeline_id FROM lead_stages WHERE code = ?", Long.class, code);
    }

    private Long formPipeline(String formId) {
        return jdbc.queryForObject("SELECT pipeline_id FROM meta_lead_forms WHERE form_id = ?", Long.class, formId);
    }

    @Test
    void v101_idempotent_movesVacancyStagesAndForms_seedsPipelines() {
        Assumptions.assumeTrue(isPostgres(), "faqat PostgreSQL (pgtest)");

        // Eski holat: voronkasiz bosqichlar (prod da V101 gacha shunday edi)
        inTx(() -> {
            stageRepository.save(stage(OLD_VACANCY, 51, StageCategory.OTHER));
            stageRepository.save(stage(OLD_SALES, 52, StageCategory.ACTIVE));
        });
        jdbc.execute("ALTER TABLE lead_stages ALTER COLUMN pipeline_id DROP NOT NULL");
        jdbc.update("UPDATE lead_stages SET pipeline_id = NULL WHERE code IN (?, ?)", OLD_VACANCY, OLD_SALES);

        // Formalar: HR turi; nomida "vakansiya"; kampaniya nomi lidlarda; oddiy forma
        inTx(() -> {
            formRepository.save(MetaLeadForm.builder().formId("v101-hr").name("Ariza").leadType(MetaFormType.HR).build());
            formRepository.save(MetaLeadForm.builder().formId("v101-name").name("MA | Vakansiya operator kuz")
                .leadType(MetaFormType.STUDENT).build());
            formRepository.save(MetaLeadForm.builder().formId("v101-camp").name("Lead form 3")
                .leadType(MetaFormType.UNMAPPED).build());
            formRepository.save(MetaLeadForm.builder().formId("v101-plain").name("Ingliz tili kursi")
                .leadType(MetaFormType.STUDENT).build());
            leadRepository.save(Lead.builder().fullName("Nomzod").phone("+998900000101").status("NEW")
                .converted(false).metaFormId("v101-camp").metaCampaignName("MA | vakansiya operator 2026").build());
        });

        runScript();
        runScript();
        leadStageService.invalidate();

        List<String> codes = jdbc.queryForList("SELECT code FROM lead_pipelines ORDER BY sort_order, id", String.class);
        assertThat(codes).containsExactly("SALES", "HR");
        Long salesId = jdbc.queryForObject("SELECT id FROM lead_pipelines WHERE code = 'SALES'", Long.class);
        Long hrId = jdbc.queryForObject("SELECT id FROM lead_pipelines WHERE code = 'HR'", Long.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lead_pipelines WHERE is_default", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT is_default FROM lead_pipelines WHERE code = 'SALES'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT counts_in_sales FROM lead_pipelines WHERE code = 'HR'", Boolean.class))
            .isFalse();
        assertThat(jdbc.queryForObject("SELECT visible_roles FROM lead_pipelines WHERE code = 'HR'", String.class))
            .contains("SALES_HEAD").doesNotContain("SALES_MANAGER");

        assertThat(pipelineOf(OLD_VACANCY)).isEqualTo(hrId);
        assertThat(jdbc.queryForObject("SELECT category FROM lead_stages WHERE code = ?", String.class, OLD_VACANCY))
            .as("OTHER → ACTIVE").isEqualTo("ACTIVE");
        assertThat(pipelineOf(OLD_SALES)).isEqualTo(salesId);
        assertThat(pipelineOf("NEW")).isEqualTo(salesId);
        assertThat(pipelineOf("HR_HIRED")).isEqualTo(hrId);
        assertThat(pipelineOf("HR_REJECTED")).isEqualTo(hrId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lead_stages WHERE code = 'HR_HIRED'", Integer.class))
            .as("ikki marta — bitta").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns "
            + "WHERE table_name = 'lead_stages' AND column_name = 'pipeline_id'", String.class)).isEqualTo("NO");

        assertThat(formPipeline("v101-hr")).isEqualTo(hrId);
        assertThat(formPipeline("v101-name")).isEqualTo(hrId);
        assertThat(formPipeline("v101-camp")).isEqualTo(hrId);
        assertThat(formPipeline("v101-plain")).as("oddiy forma — standart (null)").isNull();

        // UTM: ustunlar, jadval, indekslar (bittadan)
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'leads' "
            + "AND column_name IN ('utm_source','utm_medium','utm_campaign','utm_content','utm_term','click_id',"
            + "'landing_url','referrer','first_seen_at')", Integer.class)).isEqualTo(9);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_indexes WHERE indexname IN "
            + "('ux_utm_links_params','ux_lead_pipelines_code','ux_lead_pipelines_default','idx_leads_utm_campaign')",
            Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints "
            + "WHERE constraint_name IN ('fk_lead_stages_pipeline','fk_meta_lead_forms_pipeline',"
            + "'fk_lead_reject_reasons_pipeline','fk_utm_links_created_by')", Integer.class)).isEqualTo(4);
    }
}
