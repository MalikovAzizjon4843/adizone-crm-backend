package com.crm.config;

import com.crm.entity.LeadRejectReason;
import com.crm.repository.LeadRejectReasonRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Bo'sh {@code lead_reject_reasons} jadvalini boshlang'ich sabablar bilan to'ldiradi — V95 dagi INSERT bilan
 * AYNAN bir xil ro'yxat (migratsiyasiz muhitlar: H2 testlar, yangi o'rnatish).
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

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (repository.count() > 0) {
                return;
            }
            List<LeadRejectReason> reasons = List.of(
                reason(1, "O'qishga kirgan", false),
                reason(2, "Boshqa joy tanlagan", false),
                reason(3, "Ehtiyoj yo'qoldi", false),
                reason(4, "Lokatsiya to'g'ri kelmadi", true),
                reason(5, "Noto'g'ri raqam", false),
                reason(6, "Sifatsiz lid (Не квал)", false));
            repository.saveAll(reasons);
            log.info("lead_reject_reasons: {} ta sabab yozildi", reasons.size());
        } catch (Exception e) {
            // Seed ilovani yiqitmaydi — sabablar sozlamalardan ham qo'shiladi
            log.error("lead_reject_reasons seed bajarilmadi", e);
        }
    }

    private static LeadRejectReason reason(int sortOrder, String name, boolean requiresComment) {
        return LeadRejectReason.builder()
            .name(name)
            .requiresComment(requiresComment)
            .sortOrder(sortOrder)
            .isActive(true)
            .build();
    }
}
