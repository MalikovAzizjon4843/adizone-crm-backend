package com.crm.billing;

import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.TeacherAttribution;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.StudentGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Accrual — davr boshlanganda {@code PERIOD_CHARGE} yozish (docs/design/billing-v2.md §3.8).
 *
 * <p><b>Idempotentlik — uch qavat:</b> (1) student → SG qulfi: parallel ikki
 * {@code accrueUpTo} ketma-ket bajariladi; (2) {@code UNIQUE (student_group_id, period_start)};
 * (3) mavjud davrlar o'tkazib yuboriladi. Job bir kunda ikki marta ishlasa yoki
 * server qayta ishga tushsa, yangi yozuv paydo bo'lmaydi.
 *
 * <p><b>Quvib yetish:</b> o'tkazib yuborilgan kunlar uchun barcha boshlangan davrlar
 * yoziladi, {@code effective_date = period_start} (yozilgan kun emas) — holat haqiqiy
 * majburiyat sanasidan hisoblanadi.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccrualService {

    private static final DateTimeFormatter NOTE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final BillingLocks locks;
    private final LedgerService ledger;
    private final BillingPeriodRepository periodRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final BillingProperties properties;
    private final BillingGate gate;
    private final BillingSnapshotService snapshotService;
    private final LessonProrationService prorationService;

    /** Yozilgan davrlar va catch-up chegarasi belgisi. */
    public record AccrualResult(Long studentGroupId, List<BillingPeriod> created, boolean catchUpLimitReached) {
    }

    /** O'z qulfini oladi: student → SG. */
    @Transactional
    public AccrualResult accrueUpTo(Long studentGroupId, LocalDate asOf) {
        gate.requireWritable();
        Long studentId = studentGroupRepository.findStudentIdById(studentGroupId)
            .orElseThrow(() -> new ResourceNotFoundException("StudentGroup", studentGroupId));
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, studentGroupId);
        return accrueLocked(sg, asOf);
    }

    /** Kunlik job: har SG alohida tranzaksiyada — biri yiqilsa qolganlari davom etadi. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AccrualResult accrueInNewTransaction(Long studentGroupId, LocalDate asOf) {
        return accrueUpTo(studentGroupId, asOf);
    }

    /**
     * Chaqiruvchi student → SG qulfini allaqachon olgan (to'lov, unfreeze, trial
     * konvertatsiyasi). Rejadagi ACCRUAL qatorlari aynan shu yerda yoziladi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AccrualResult accrueLocked(StudentGroup sg, LocalDate asOf) {
        AccrualCalculator.Result due = plan(sg, asOf);
        if (!due.charges().isEmpty()) {
            trimOverlappingPrevious(sg, due.charges().get(0).periodStart());
        }

        List<BillingPeriod> created = new ArrayList<>();
        for (AccrualCalculator.DueCharge charge : due.charges()) {
            BillingPeriod period = periodRepository.save(BillingPeriod.builder()
                .studentGroupId(sg.getId())
                .periodStart(charge.periodStart())
                .periodEnd(charge.periodEnd())
                .fee(charge.fee())
                .discountPercentage(charge.discountPercentage())
                .amount(charge.amount())
                .proratedLessons(charge.proratedLessons())
                .lessonPrice(charge.lessonPrice())
                .manualAmount(charge.manual())
                // Payroll v3: o'qituvchi ulushi dars turiga qarab — davr yozilgan paytdagisi
                .lessonType(sg.getGroup() != null ? sg.getGroup().getLessonType() : null)
                .status(BillingPeriodStatus.CHARGED)
                // Payroll v2 (§8): davr yozilgan paytdagi o'qituvchi — keyin almashsa ham shu qoladi
                .teacherId(currentTeacherId(sg))
                .teacherSource(TeacherAttribution.LIVE)
                .build());
            // d = 100: davr qatori bor (idempotentlik), ledger yozuvi yo'q (§3.5)
            if (charge.amount().signum() > 0) {
                BalanceTransaction tx = ledger.post(LedgerService.Entry.builder()
                    .enrollment(sg)
                    .type(BalanceTransactionType.PERIOD_CHARGE)
                    .amount(charge.amount().negate())
                    .effectiveDate(charge.periodStart())
                    .billingPeriodId(period.getId())
                    .note(periodNote(charge))
                    .build());
                period.setChargeTxId(tx.getId());
            }
            created.add(period);
        }

        if (due.catchUpLimitReached()) {
            log.warn("Accrual catch-up chegarasi ({}) sg={} — qolgan davrlar qo'lda tekshirilsin",
                properties.getMaxCatchUp(), sg.getId());
        }
        if (!created.isEmpty()) {
            log.info("Accrual sg={} → {} davr (oxirgisi {})", sg.getId(), created.size(),
                created.get(created.size() - 1).getPeriodStart());
        }
        snapshotService.refresh(sg);
        return new AccrualResult(sg.getId(), created, due.catchUpLimitReached());
    }

    /**
     * Yozmasdan: {@code asOf} gacha hisoblanishi kerak bo'lgan davrlar. To'lov
     * preview'i (§5.2 qadam 3) va accrual shu bitta hisobdan foydalanadi.
     */
    public AccrualCalculator.Result plan(StudentGroup sg, LocalDate asOf) {
        return plan(sg, asOf, AccrualCalculator.State.of(sg));
    }

    /**
     * {@link #plan(StudentGroup, LocalDate)} — guruh tugash sanasi o'rniga {@code groupEnd} bilan (R3). Guruh
     * {@code end_date} o'zgarishi preview'i ({@code GroupEndDateService.impact}) aynan accrual yozadigan davrlarni ko'radi.
     */
    public AccrualCalculator.Result planWithGroupEnd(StudentGroup sg, LocalDate asOf, LocalDate groupEnd) {
        return plan(sg, asOf, AccrualCalculator.State.of(sg).withGroupEndDate(groupEnd));
    }

    /** {@link #plan(StudentGroup, LocalDate)} — berilgan holat bilan (o'qishni tugatish preview'i). */
    public AccrualCalculator.Result plan(StudentGroup sg, LocalDate asOf, AccrualCalculator.State state) {
        if (Boolean.TRUE.equals(sg.getBillingHold())) {
            // §9.7 MIGRATION_PENDING: migratsiya qo'lda qayta qo'llanguncha davr yozilmaydi
            return AccrualCalculator.Result.empty();
        }
        List<BillingCalendar.Span> existing = periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId())
            .stream().map(p -> new BillingCalendar.Span(p.getPeriodStart(), p.getPeriodEnd())).toList();
        return AccrualCalculator.dueChargesAfter(state, existing, asOf, properties.getMaxCatchUp(),
            prorationService.forEnrollment(sg));
    }

    /**
     * QAROR 1 (§14.7): eski qoida (29–31 → oy oxiri) bilan yozilgan oxirgi davr (masalan 29.09–30.10) yangi davr boshi
     * (29.10) bilan ustma-ust tushsa — uning oxiri {@code newStart − 1} ga qisqartiriladi. Summa, ledger, holat o'zgarmaydi
     * (proratsiya yo'q); faqat chegara — muzlatish qaytarimi va re-anchor cheklovi to'g'ri hisoblansin.
     */
    private void trimOverlappingPrevious(StudentGroup sg, LocalDate newStart) {
        LocalDate anchor = sg.getPaymentStartDate();
        for (BillingPeriod p : periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId())) {
            if (anchor != null && !p.getPeriodStart().isBefore(anchor) && p.getPeriodStart().isBefore(newStart)
                    && p.getPeriodEnd() != null && !p.getPeriodEnd().isBefore(newStart)) {
                log.info("Davr chegarasi qisqartirildi sg={} davr={} {} → {} (kalendar QAROR 1)",
                    sg.getId(), p.getId(), p.getPeriodEnd(), newStart.minusDays(1));
                p.setPeriodEnd(newStart.minusDays(1));
                periodRepository.save(p);
            }
        }
    }

    private static Long currentTeacherId(StudentGroup sg) {
        return sg.getGroup() != null && sg.getGroup().getTeacher() != null
            ? sg.getGroup().getTeacher().getId() : null;
    }

    static String periodNote(AccrualCalculator.DueCharge charge) {
        String note = charge.periodStart().format(NOTE_FMT) + "–" + charge.periodEnd().format(NOTE_FMT);
        if (charge.manual()) {
            return note + " (oxirgi davr, summa qo'lda)";
        }
        return charge.prorated()
            ? note + " (" + charge.proratedLessons() + " dars × " + groupedSum(charge.lessonPrice()) + ")"
            : note;
    }

    /** {@code 250000} → {@code "250 000"} (izohlar uchun). */
    static String groupedSum(java.math.BigDecimal value) {
        java.text.DecimalFormatSymbols symbols = new java.text.DecimalFormatSymbols(java.util.Locale.ROOT);
        symbols.setGroupingSeparator(' ');
        return new java.text.DecimalFormat("#,##0", symbols).format(Money.nz(value));
    }
}
