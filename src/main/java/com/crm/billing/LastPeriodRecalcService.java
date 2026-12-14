package com.crm.billing;

import com.crm.dto.response.GroupEndDateDtos;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.PaymentType;
import com.crm.repository.BillingPeriodRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Yozilgan oxirgi davrni qayta hisoblash (buyurtmachi qoidasi 2026-10-10): guruh tugash sanasi o'zgarganda
 * ({@link GroupEndDateService#catchUp}) va qoida oldidan to'liq narx bilan yozilgan davrlar uchun bir martalik
 * tuzatishda ({@code POST /api/admin/repair/prorate-last-periods}).
 *
 * <p>Qamrov — yozilmaning CHARGED, migratsiyadan bo'lmagan davrlari ichida: guruh tugash sanasi tushadigani
 * ({@link AccrualCalculator#isLastPeriod}) yoki avval darslar bo'yicha hisoblangani ({@code prorated_lessons}).
 * Yangi summa — {@link AccrualCalculator#periodCharge} davrning o'z narxi ({@code fee}, {@code discount_percentage})
 * bilan. Farq: oshsa — qo'shimcha {@code PERIOD_CHARGE}, kamaysa — {@code PERIOD_REFUND}; ikkalasi davr effective
 * sanasi bilan va asl charge'ga bog'langan ({@code related_tx_id}) — FIFO'da aynan o'sha majburiyatni o'zgartiradi.
 * Davr {@code amount}, {@code prorated_lessons}, {@code lesson_price} yangilanadi. Tugashdan keyin boshlangan davrga,
 * PER_LESSON yozilmaga, muzlatishda qaytarilgan va migratsiya davrlariga tegilmaydi. Takroriy chaqiruv — farq yo'q.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LastPeriodRecalcService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final BillingPeriodRepository periodRepository;
    private final com.crm.repository.BalanceTransactionRepository transactionRepository;
    private final LedgerService ledger;
    private final LessonProrationService prorationService;

    /** Yozmasdan — guruhning joriy tugash sanasi bilan. */
    public List<GroupEndDateDtos.Recalc> plan(StudentGroup sg) {
        return plan(sg, sg.getGroup() != null ? sg.getGroup().getEndDate() : null);
    }

    /**
     * Yozmasdan — {@code groupEnd} bilan (end-date-impact preview'i). Samarali tugash —
     * {@code min(groupEnd, planned_end_date)}, oxirgi davr shartlari (individual dars narxi, qo'lda summa) yozilmaning
     * joriy qiymatlari ({@link AccrualCalculator.LastTerms#of}).
     */
    public List<GroupEndDateDtos.Recalc> plan(StudentGroup sg, LocalDate groupEnd) {
        return plan(sg, groupEnd, sg.getPlannedEndDate(), AccrualCalculator.LastTerms.of(sg));
    }

    /** Yozmasdan — aniq tugatish sanasi va shartlar bilan (o'qishni tugatish preview'i). */
    public List<GroupEndDateDtos.Recalc> plan(StudentGroup sg, LocalDate groupEnd, LocalDate plannedEnd,
                                              AccrualCalculator.LastTerms terms) {
        List<GroupEndDateDtos.Recalc> out = new ArrayList<>();
        if (sg.getId() == null || sg.getPaymentType() == PaymentType.PER_LESSON) {
            return out;
        }
        LocalDate endDate = AccrualCalculator.effectiveEnd(groupEnd, plannedEnd);
        AccrualCalculator.Proration proration = prorationService.forEnrollment(sg);
        for (BillingPeriod p : periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId())) {
            if (p.getStatus() != BillingPeriodStatus.CHARGED || p.getMigrationRunId() != null || p.getFee() == null) {
                continue;
            }
            if (endDate != null && p.getPeriodStart().isAfter(endDate)) {
                continue;
            }
            boolean wasManual = Boolean.TRUE.equals(p.getManualAmount());
            boolean last = AccrualCalculator.isLastPeriod(endDate, p.getPeriodStart(), p.getPeriodEnd());
            if (!last && p.getProratedLessons() == null && !wasManual) {
                continue;
            }
            // Ko'chirilgan davr (V100): faqat tugash sanasi ichiga tushsa va faqat kamaytirish — uning summasi manba
            // guruhda olingan, bu yerda qo'shimcha PERIOD_CHARGE yozilmaydi
            if (p.carried() && !last) {
                continue;
            }
            AccrualCalculator.DueCharge expected = AccrualCalculator.periodCharge(p.getPeriodStart(), p.getPeriodEnd(),
                p.getFee(), p.getDiscountPercentage(), endDate, proration, terms);
            BigDecimal old = Money.nz(p.getAmount());
            if (p.carried() && expected.amount().compareTo(old) > 0) {
                continue;
            }
            if (Money.eq(old, expected.amount()) && Objects.equals(p.getProratedLessons(), expected.proratedLessons())
                    && wasManual == expected.manual()) {
                continue;
            }
            out.add(new GroupEndDateDtos.Recalc(p.getId(), sg.getId(), p.getPeriodStart(), p.getPeriodEnd(),
                Money.normalize(old), Money.normalize(expected.amount()),
                Money.normalize(expected.amount().subtract(old)), p.getProratedLessons(), expected.proratedLessons(),
                expected.lessonPrice() != null ? Money.normalize(expected.lessonPrice()) : null, p.getChargeTxId(),
                expected.manual(), endDate));
        }
        return out;
    }

    /**
     * Rejani yozadi. Chaqiruvchi student → yozilma qulfini olgan; snapshot'ni chaqiruvchi yangilaydi
     * (catch-up'da {@link AccrualService#accrueLocked}, tuzatishda — alohida).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<GroupEndDateDtos.Recalc> apply(StudentGroup sg) {
        LocalDate groupEnd = sg.getGroup() != null ? sg.getGroup().getEndDate() : null;
        return apply(sg, plan(sg, groupEnd));
    }

    /** Berilgan rejani yozadi (ko'chirilgan davr ta'miri faqat o'z davri qatorini beradi). */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<GroupEndDateDtos.Recalc> apply(StudentGroup sg, List<GroupEndDateDtos.Recalc> plan) {
        for (GroupEndDateDtos.Recalc r : plan) {
            BillingPeriod p = periodRepository.findById(r.periodId()).orElseThrow();
            if (r.diff().signum() != 0) {
                // Ko'chirilgan davr: qaytarim qarz bilan o'tgan TRANSFER_IN ga bog'lanadi, charge_tx_id bo'sh qoladi
                Long related = p.carried() ? carriedRelatedTxId(p) : p.getChargeTxId();
                BalanceTransaction tx = ledger.post(LedgerService.Entry.builder()
                    .enrollment(sg)
                    .type(r.diff().signum() > 0 ? BalanceTransactionType.PERIOD_CHARGE : BalanceTransactionType.PERIOD_REFUND)
                    .amount(r.diff().negate())
                    .effectiveDate(p.getPeriodStart())
                    .billingPeriodId(p.getId())
                    .relatedTxId(related)
                    .note(note(r))
                    .build());
                if (p.getChargeTxId() == null && !p.carried()) {
                    p.setChargeTxId(tx.getId());
                }
            }
            p.setAmount(r.newAmount());
            p.setProratedLessons(r.newLessons());
            p.setLessonPrice(r.lessonPrice());
            p.setManualAmount(r.manual());
            periodRepository.save(p);
            log.info("Oxirgi davr qayta hisoblandi sg={} davr={} {} → {} (darslar {})", sg.getId(), p.getId(),
                r.oldAmount().toPlainString(), r.newAmount().toPlainString(), r.newLessons());
        }
        return plan;
    }

    /** Qarz (manfiy) bilan o'tgan TRANSFER_IN — {@link EnrollmentLifecycleService#refundRelatedTxId} bilan bir qoida. */
    private Long carriedRelatedTxId(BillingPeriod p) {
        if (p.getCarriedTxId() == null) {
            return null;
        }
        return transactionRepository.findById(p.getCarriedTxId())
            .filter(t -> Money.nz(t.getAmount()).signum() < 0)
            .map(BalanceTransaction::getId)
            .orElse(null);
    }

    private static String note(GroupEndDateDtos.Recalc r) {
        String text = "Oxirgi davr qayta hisoblandi (tugash "
            + (r.endDate() != null ? r.endDate().format(FMT) : "—") + "): " + r.start().format(FMT) + "–" + r.end().format(FMT)
            + ", " + AccrualService.groupedSum(r.oldAmount()) + " → " + AccrualService.groupedSum(r.newAmount());
        if (r.manual()) {
            return text + " (summa qo'lda)";
        }
        return r.newLessons() != null
            ? text + " (" + r.newLessons() + " dars × " + AccrualService.groupedSum(r.lessonPrice()) + ")"
            : text;
    }
}
