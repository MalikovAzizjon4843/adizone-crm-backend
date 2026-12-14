package com.crm.config;

import com.crm.entity.LeadPipeline;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.service.LeadStageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Bo'sh {@code lead_pipelines} jadvalini SALES ("Sotuv", default, sotuvga kiradi) va HR ("Vakansiya", sotuvga
 * kirmaydi, SA/ADMIN/SALES_HEAD ko'radi) bilan to'ldiradi — V101 bilan bir xil. {@link LeadStageSeeder} dan OLDIN
 * ({@code @Order(90)}): sotuv bosqichlari default voronkaga, HR bosqichlari HR ga yoziladi.
 *
 * <p>Faqat BO'SH jadvalga yoziladi (admin o'zgartirgan nom / rollar qayta tiklanmaydi). Voronkasiz bosqichlar
 * (V101 dan oldingi {@code ddl-auto} holati) default voronkaga biriktiriladi.
 *
 * <p>O'chirish: {@code app.lead-pipelines.seed: false}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@Order(value = 90)
@ConditionalOnProperty(name = "app.lead-pipelines.seed", havingValue = "true", matchIfMissing = true)
public class LeadPipelineSeeder implements ApplicationRunner {

    private final LeadPipelineRepository pipelineRepository;
    private final LeadStageRepository stageRepository;
    private final LeadStageService leadStageService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (pipelineRepository.count() == 0) {
                pipelineRepository.saveAll(List.of(
                    LeadPipeline.builder().code(LeadPipeline.SALES).nameUz("Sotuv").nameRu("Продажи").nameEn("Sales")
                        .sortOrder(1).isDefault(true).active(true).countsInSales(true)
                        .visibleRoles(LeadPipeline.DEFAULT_VISIBLE_ROLES).build(),
                    LeadPipeline.builder().code(LeadPipeline.HR).nameUz("Vakansiya").nameRu("Вакансии")
                        .nameEn("Vacancies").sortOrder(2).isDefault(false).active(true).countsInSales(false)
                        .visibleRoles("SUPER_ADMIN,ADMIN,SALES_HEAD").build()));
                log.info("lead_pipelines: SALES va HR yozildi");
            }
            Long defaultId = pipelineRepository.findAllByOrderBySortOrderAscIdAsc().stream()
                .filter(p -> Boolean.TRUE.equals(p.getIsDefault())).map(LeadPipeline::getId).findFirst().orElse(null);
            if (defaultId != null) {
                var orphan = stageRepository.findAll().stream().filter(s -> s.getPipelineId() == null).toList();
                if (!orphan.isEmpty()) {
                    orphan.forEach(s -> s.setPipelineId(defaultId));
                    stageRepository.saveAll(orphan);
                    log.info("lead_stages: {} ta voronkasiz bosqich default voronkaga biriktirildi", orphan.size());
                }
            }
            leadStageService.invalidate();
        } catch (Exception e) {
            // Seed ilovani yiqitmaydi — V101 qo'lda bajariladi
            log.error("lead_pipelines seed bajarilmadi", e);
        }
    }
}
