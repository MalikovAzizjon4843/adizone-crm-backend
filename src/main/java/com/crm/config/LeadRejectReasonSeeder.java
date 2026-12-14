package com.crm.config;

import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadRejectReason;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadRejectReasonRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Bo'sh {@code lead_reject_reasons} jadvalini boshlang'ich sabablar bilan to'ldiradi — V95 dagi INSERT bilan
 * AYNAN bir xil ro'yxat (migratsiyasiz muhitlar: H2 testlar, yangi o'rnatish). V102: sotuv sabablari SALES
 * voronkasiga, HR ("Vakansiya") sabablari HR ga — migratsiya natijasi bilan bir xil. {@link LeadPipelineSeeder}
 * ({@code @Order(90)}) dan keyin ishlaydi; voronka topilmasa sabab voronkasiz (hammasi uchun) yoziladi.
 *
 * <p>{@link LeadStageSeeder} qoidasi: <b>faqat bo'sh jadvalga</b> — admin nofaol qilgan yoki nomini o'zgartirgan
 * sabab har ishga tushishda tiklanmasin. O'chirish: {@code app.lead-reject-reasons.seed: false}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@Order(value = 101)
@ConditionalOnProperty(
    name = "app.lead-reject-reasons.seed",
    havingValue = "true",
    matchIfMissing = true)
public class LeadRejectReasonSeeder implements ApplicationRunner {

    private final LeadRejectReasonRepository repository;
    private final LeadPipelineRepository pipelineRepository;

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (repository.count() > 0) {
                return;
            }
            Long salesId = pipelineRepository.findByCode(LeadPipeline.SALES).map(LeadPipeline::getId).orElse(null);
            Long hrId = pipelineRepository.findByCode(LeadPipeline.HR).map(LeadPipeline::getId).orElse(null);
            List<LeadRejectReason> reasons = new ArrayList<>(List.of(
                reason(1, "O'qishga kirgan", false, salesId),
                reason(2, "Boshqa joy tanlagan", false, salesId),
                reason(3, "Ehtiyoj yo'qoldi", false, salesId),
                reason(4, "Lokatsiya to'g'ri kelmadi", true, salesId),
                reason(5, "Noto'g'ri raqam", false, salesId),
                reason(6, "Sifatsiz lid (Не квал)", false, salesId)));
            if (hrId != null) {
                reasons.addAll(hrReasons(hrId));
            }
            repository.saveAll(reasons);
            log.info("lead_reject_reasons: {} ta sabab yozildi", reasons.size());
        } catch (Exception e) {
            // Seed ilovani yiqitmaydi — sabablar sozlamalardan ham qo'shiladi
            log.error("lead_reject_reasons seed bajarilmadi", e);
        }
    }

    /** V102 dagi HR sabablari — AYNAN bir xil nomlar va tartib ("Boshqa" — izoh majburiy). */
    public static List<LeadRejectReason> hrReasons(Long hrPipelineId) {
        return List.of(
            reason(1, "Nomzod mos kelmadi", false, hrPipelineId),
            reason(2, "Javob bermadi / bog'lanib bo'lmadi", false, hrPipelineId),
            reason(3, "Boshqa ish topdi", false, hrPipelineId),
            reason(4, "Maosh/shart to'g'ri kelmadi", false, hrPipelineId),
            reason(5, "Boshqa", true, hrPipelineId));
    }

    private static LeadRejectReason reason(int sortOrder, String name, boolean requiresComment, Long pipelineId) {
        return LeadRejectReason.builder()
            .name(name)
            .requiresComment(requiresComment)
            .sortOrder(sortOrder)
            .isActive(true)
            .pipelineId(pipelineId)
            .build();
    }
}
