package com.crm.billing;

import com.crm.dto.response.BillingLineDto;
import com.crm.dto.response.FreezeStudentResponse;
import com.crm.dto.response.ManualTransferDtos.Source;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.Group;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.StudentStatusHistory;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.AttendanceStatus;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.PaymentType;
import com.crm.entity.enums.StudentStatus;
import com.crm.entity.enums.StudyFormat;
import com.crm.exception.CodedException;
import com.crm.exception.ConflictException;
import com.crm.repository.AttendanceRepository;
import com.crm.repository.BalanceTransactionRepository;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.crm.repository.StudentStatusHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Yozilma hayot sikli (billing v2 §6.7–§6.10, §3.6): muzlatish, qaytarish, guruhga
 * ko'chirish, guruhdan chiqish, langarni o'zgartirish. Hammasi ledger orqali (I2) va
 * qulf ostida (§7.2: student → SG).
 *
 * <p>Muzlatish preview'i va o'zi bitta {@link #planFreeze} dan foydalanadi (§5.1 tamoyili).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EnrollmentLifecycleService {

    static final List<AttendanceStatus> BILLABLE =
        List.of(AttendanceStatus.PRESENT, AttendanceStatus.ABSENT, AttendanceStatus.LATE);
    public static final String EXIT_FROZEN = "FROZEN";
    static final String EXIT_TRANSFERRED = "TRANSFERRED";
    static final int FREEZE_MAX_BACK_DAYS = 30;
    /**
     * O'tgan sana bilan muzlatish ({@code frozenFrom}, SA/ADMIN, izoh majburiy) va muzlatish sanasini o'zgartirish:
     * bugundan ko'pi bilan shuncha kun oldin.
     */
    public static final int FROZEN_FROM_MAX_BACK_DAYS = 31;
    /** Muzlatish qaytarimi izohlari — muzlatish sanasini o'zgartirish aynan shu yozuvlarni topadi. */
    static final String NOTE_FREEZE_PARTIAL = "Muzlatish qaytarimi: ";
    static final String NOTE_FREEZE_FULL = "Davr to'liq qaytarildi: ";
    /** Ko'chirilgan davr ta'miri yozgan muzlatish qaytarimi ({@code TransferCarryRepairService}). */
    public static final String NOTE_FREEZE_CARRIED_REPAIR = "Ko'chirilgan davr ta'miri (muzlatish): ";

    private final BillingLocks locks;
    private final LedgerService ledger;
    private final AccrualService accrualService;
    private final BillingSnapshotService snapshotService;
    private final BillingStatusService statusService;
    private final BillingGate gate;
    private final StudentGroupRepository studentGroupRepository;
    private final StudentRepository studentRepository;
    private final BillingPeriodRepository periodRepository;
    private final BalanceTransactionRepository transactionRepository;
    private final AttendanceRepository attendanceRepository;
    private final StudentStatusHistoryRepository historyRepository;
    private final StudentStatusService studentStatusService;
    private final com.crm.repository.EnrollmentTransferLinkRepository transferLinkRepository;
    private final Clock billingClock;

    // ════════════════════════════════════════════════════════════════════
    // Muzlatish (§6.7)
    // ════════════════════════════════════════════════════════════════════

    /** Bitta davr uchun qaytarim. {@code period == null} — davr hali yozilmagan (preview). */
    public record PlannedRefund(BillingPeriod period, LocalDate periodStart, LocalDate periodEnd,
                                BigDecimal amount, BigDecimal refund, boolean full) {
    }

    public record FreezePlan(StudentGroup enrollment, LocalDate freezeDate, List<BillingLineDto> lines,
                             List<PlannedRefund> refunds, BigDecimal refundTotal,
                             BigDecimal balanceBefore, BillingSnapshot after) {
    }

    /**
     * Yozmasdan: muzlatish nimani yozadi. MONTHLY — {@code freezeDate} ni o'z ichiga olgan
     * davrdan proporsional, keyin boshlangan davrlardan to'liq {@code PERIOD_REFUND};
     * hali yozilmagan (bugungacha boshlangan) davrlar "pending" PERIOD_CHARGE bo'lib
     * ko'rsatiladi — freeze ularni avval yozadi. PER_LESSON — ledger yozuvi yo'q.
     */
    public FreezePlan planFreeze(StudentGroup sg, LocalDate freezeDate, LocalDate today) {
        return planFreeze(sg, freezeDate, today, FREEZE_MAX_BACK_DAYS);
    }

    /** {@code maxBackDays} — oddiy muzlatishda 30, o'tgan sana bilan ({@code frozenFrom}) 31. */
    private FreezePlan planFreeze(StudentGroup sg, LocalDate freezeDate, LocalDate today, int maxBackDays) {
        validateFreezeDate(sg, freezeDate, today, maxBackDays);
        List<BillingLineDto> lines = new ArrayList<>();
        List<FifoDebt.Line> planned = new ArrayList<>();
        List<LocalDate> plannedStarts = new ArrayList<>();
        List<PlannedRefund> refunds = new ArrayList<>();

        if (!isPerLesson(sg)) {
            List<PlannedRefund> candidates = new ArrayList<>();
            for (BillingPeriod p : periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId())) {
                if (freezeEligible(p)) {
                    candidates.add(new PlannedRefund(p, p.getPeriodStart(), p.getPeriodEnd(), p.getAmount(), null, false));
                }
            }
            for (AccrualCalculator.DueCharge due : accrualService.plan(sg, today).charges()) {
                plannedStarts.add(due.periodStart());
                if (due.amount().signum() <= 0) {
                    continue;
                }
                lines.add(BillingLineDto.builder()
                    .type(BalanceTransactionType.PERIOD_CHARGE.name())
                    .amount(Money.normalize(due.amount().negate()))
                    .effectiveDate(due.periodStart())
                    .note(AccrualService.periodNote(due))
                    .pending(true)
                    .build());
                planned.add(new FifoDebt.Line(null, due.amount().negate(), due.periodStart(), null));
                candidates.add(new PlannedRefund(null, due.periodStart(), due.periodEnd(), due.amount(), null, false));
            }

            for (PlannedRefund c : candidates) {
                BigDecimal prior = c.period() != null ? Money.nz(c.period().getRefundedAmount()) : BigDecimal.ZERO;
                BigDecimal refund = freezeRefund(c.periodStart(), c.periodEnd(), c.amount(), prior, freezeDate);
                if (refund.signum() <= 0) {
                    continue;
                }
                boolean full = !c.periodStart().isBefore(freezeDate);
                refunds.add(new PlannedRefund(c.period(), c.periodStart(), c.periodEnd(), c.amount(), refund, full));
                lines.add(BillingLineDto.builder()
                    .type(BalanceTransactionType.PERIOD_REFUND.name())
                    .amount(Money.normalize(refund))
                    .effectiveDate(freezeDate)
                    .note(refundNote(c.periodStart(), c.periodEnd(), full))
                    .pending(true)
                    .build());
                planned.add(new FifoDebt.Line(null, refund, freezeDate, null));
            }
        }

        BigDecimal total = refunds.stream().map(PlannedRefund::refund).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal before = Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));
        BillingSnapshot after = statusService.snapshotWith(sg, planned, plannedStarts, today);
        return new FreezePlan(sg, freezeDate, lines, refunds, total, before, after);
    }

    @Transactional(readOnly = true)
    public FreezeStudentResponse previewFreeze(Long studentId, Long groupId, LocalDate freezeDate) {
        return previewFreeze(studentId, groupId, freezeDate, null);
    }

    /** Preview; {@code frozenFrom} — o'tgan sana bilan muzlatish (qoidalari {@link #validateFrozenFrom}). */
    @Transactional(readOnly = true)
    public FreezeStudentResponse previewFreeze(Long studentId, Long groupId, LocalDate freezeDate, LocalDate frozenFrom) {
        LocalDate today = statusService.today();
        StudentGroup sg = resolveActive(studentId, groupId);
        LocalDate date = requestedFreezeDate(freezeDate, frozenFrom);
        if (frozenFrom != null) {
            validateFrozenFrom(sg, frozenFrom, today);
        }
        FreezePlan plan = planFreeze(sg, date != null ? date : today, today,
            frozenFrom != null ? FROZEN_FROM_MAX_BACK_DAYS : FREEZE_MAX_BACK_DAYS);
        boolean allFrozen = otherActive(studentId, sg.getId()) == 0;
        return toResponse(plan, frozenStatus(plan.after(), today), allFrozen);
    }

    /** {@code POST /api/students/{id}/freeze}: faqat tanlangan yozilma (§6.7). */
    @Transactional
    public FreezeStudentResponse freeze(Long studentId, Long groupId, LocalDate freezeDate,
                                        String reason, String note) {
        return freeze(studentId, groupId, freezeDate, null, reason, note);
    }

    /**
     * {@code frozenFrom} — o'tgan sana bilan muzlatish: SA/ADMIN, izoh majburiy, bugundan ko'pi bilan
     * {@value #FROZEN_FROM_MAX_BACK_DAYS} kun oldin, {@code join_date} dan va oxirgi billable davomatdan oldin emas.
     * Qaytarim shu sanadan (oddiy muzlatish formulasi). {@code freezeDate} (eski maydon) qoidalari o'zgarmagan.
     */
    @Transactional
    public FreezeStudentResponse freeze(Long studentId, Long groupId, LocalDate freezeDate, LocalDate frozenFrom,
                                        String reason, String note) {
        gate.requireWritable();
        LocalDate date = requestedFreezeDate(freezeDate, frozenFrom);
        if (frozenFrom != null) {
            requireBackdateRights(note);
        }
        StudentGroup candidate = resolveActive(studentId, groupId);
        return freezeEnrollment(candidate.getId(), date, frozenFrom != null, reason, note);
    }

    /** Avto-arxiv (§13 #25): har SG alohida tranzaksiyada. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FreezeStudentResponse freezeInNewTransaction(Long studentGroupId, String reason, String note) {
        gate.requireWritable();
        return freezeEnrollment(studentGroupId, null, false, reason, note);
    }

    private FreezeStudentResponse freezeEnrollment(Long studentGroupId, LocalDate requestedDate, boolean backdated,
                                                   String reason, String note) {
        LocalDate today = statusService.today();
        LocalDate freezeDate = requestedDate != null ? requestedDate : today;
        Long studentId = studentGroupRepository.findStudentIdById(studentGroupId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", studentGroupId));
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, studentGroupId);
        if (!Boolean.TRUE.equals(sg.getIsActive()) || sg.getFrozenFrom() != null) {
            throw new ConflictException("student.freeze.already");
        }
        if (backdated) {
            validateFrozenFrom(sg, freezeDate, today);
        }
        BigDecimal before = Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));

        List<BillingLineDto> written = new ArrayList<>();
        for (BillingPeriod p : accrualService.accrueLocked(sg, today).created()) {
            if (p.getChargeTxId() != null) {
                written.add(BillingLineDto.builder()
                    .type(BalanceTransactionType.PERIOD_CHARGE.name())
                    .amount(Money.normalize(p.getAmount().negate()))
                    .effectiveDate(p.getPeriodStart())
                    .note(AccrualService.periodNote(new AccrualCalculator.DueCharge(
                        p.getPeriodStart(), p.getPeriodEnd(), p.getFee(), p.getDiscountPercentage(), p.getAmount(),
                        p.getProratedLessons(), p.getLessonPrice())))
                    .ledgerTxId(p.getChargeTxId())
                    .build());
            }
        }

        FreezePlan plan = planFreeze(sg, freezeDate, today, backdated ? FROZEN_FROM_MAX_BACK_DAYS : FREEZE_MAX_BACK_DAYS);
        for (PlannedRefund r : plan.refunds()) {
            BillingPeriod period = r.period();
            if (period == null) {
                // accrual catch-up chegarasi: davr yozilmay qoldi — avval accrual tugallansin
                throw new ConflictException("billing.catchUp.limit");
            }
            BalanceTransaction tx = ledger.post(LedgerService.Entry.builder()
                .enrollment(sg)
                .type(BalanceTransactionType.PERIOD_REFUND)
                .amount(r.refund())
                .effectiveDate(freezeDate)
                .relatedTxId(refundRelatedTxId(period))
                .billingPeriodId(period.getId())
                .note(refundNote(r.periodStart(), r.periodEnd(), r.full()))
                .build());
            addRefund(period, r.refund());
            periodRepository.save(period);
            written.add(BillingLineDto.builder()
                .type(tx.getType().name())
                .amount(Money.normalize(tx.getAmount()))
                .effectiveDate(freezeDate)
                .note(tx.getNote())
                .ledgerTxId(tx.getId())
                .build());
        }

        sg.setIsActive(false);
        sg.setFrozenFrom(freezeDate);
        sg.setExitReason(EXIT_FROZEN);
        // Direktor dashboardi (§3.4): avto-arxiv alohida sabab
        sg.setExitReasonCode("AUTO_ARCHIVE".equals(reason) ? ExitReasonCode.AUTO_ARCHIVE : ExitReasonCode.FROZEN);
        sg.setExitDate(freezeDate);
        sg.setLeaveDate(freezeDate);
        sg.setExitNotes(note);
        studentGroupRepository.save(sg);
        Student student = sg.getStudent();
        String previous = student.getStatus() != null ? student.getStatus().name() : StudentStatus.ACTIVE.name();
        // Holat (FROZEN — boshqa faol yozilma qolmasa) StudentStatusService orqali, refresh ichida
        BillingSnapshot after = snapshotService.refresh(sg);

        boolean allFrozen = otherActive(studentId, sg.getId()) == 0;
        history(student, previous, student.getStatus() != null ? student.getStatus().name() : previous,
            reason != null && !reason.isBlank() ? reason : EXIT_FROZEN,
            "Muzlatildi: " + groupName(sg) + (note != null && !note.isBlank() ? " | " + note : ""),
            after.balance());

        FreezePlan result = new FreezePlan(sg, freezeDate, written, plan.refunds(), plan.refundTotal(), before, after);
        return toResponse(result, after.status(), allFrozen);
    }

    /** §13 #2: {@code ≤ bugun}, 30 kundan eski emas, oxirgi billable davomatdan oldin emas. */
    private void validateFreezeDate(StudentGroup sg, LocalDate freezeDate, LocalDate today) {
        validateFreezeDate(sg, freezeDate, today, FREEZE_MAX_BACK_DAYS);
    }

    /**
     * O'tgan sana bilan muzlatish va muzlatish sanasini o'zgartirish qoidasi: {@code ≤ bugun}, bugundan ko'pi bilan
     * {@value #FROZEN_FROM_MAX_BACK_DAYS} kun oldin, {@code join_date} dan oldin emas, oxirgi billable davomatdan oldin emas.
     */
    void validateFrozenFrom(StudentGroup sg, LocalDate frozenFrom, LocalDate today) {
        validateFreezeDate(sg, frozenFrom, today, FROZEN_FROM_MAX_BACK_DAYS);
        if (sg.getJoinDate() != null && frozenFrom.isBefore(sg.getJoinDate())) {
            throw CodedException.badRequest("freeze.date.beforeJoin", sg.getJoinDate());
        }
    }

    /** {@code frozenFrom} va eski {@code freezeDate} birga kelsa — bir xil bo'lishi shart. */
    private static LocalDate requestedFreezeDate(LocalDate freezeDate, LocalDate frozenFrom) {
        if (frozenFrom != null && freezeDate != null && !frozenFrom.equals(freezeDate)) {
            throw CodedException.badRequest("freeze.date.conflict");
        }
        return frozenFrom != null ? frozenFrom : freezeDate;
    }

    /** O'tgan sana bilan muzlatish / sanani o'zgartirish: faqat SA/ADMIN, izoh majburiy. */
    private static void requireBackdateRights(String note) {
        if (!BillingAuth.hasAnyRole("SUPER_ADMIN", "ADMIN")) {
            throw CodedException.forbidden("freeze.frozenFrom.forbidden");
        }
        if (note == null || note.isBlank()) {
            throw CodedException.badRequest("freeze.frozenFrom.noteRequired");
        }
    }

    private void validateFreezeDate(StudentGroup sg, LocalDate freezeDate, LocalDate today, int maxBackDays) {
        if (freezeDate.isAfter(today)) {
            throw CodedException.badRequest("freeze.date.future");
        }
        if (freezeDate.isBefore(today.minusDays(maxBackDays))) {
            throw CodedException.badRequest("freeze.date.tooOld", maxBackDays);
        }
        if (sg.getStudent() != null && sg.getGroup() != null) {
            LocalDate last = attendanceRepository.findLastDateByStatuses(
                sg.getStudent().getId(), sg.getGroup().getId(), BILLABLE);
            if (last != null && freezeDate.isBefore(last)) {
                throw CodedException.badRequest("freeze.date.beforeAttendance", last);
            }
        }
    }

    private FreezeStudentResponse toResponse(FreezePlan plan, PaymentStatus statusAfter, boolean allFrozen) {
        StudentGroup sg = plan.enrollment();
        int lessons = sg.getStudent() != null && sg.getGroup() != null
            ? (int) attendanceRepository.countByStudentAndGroupAndStatuses(
                sg.getStudent().getId(), sg.getGroup().getId(), BILLABLE)
            : 0;
        BigDecimal balanceAfter = Money.normalize(plan.after().balance());
        FreezeStudentResponse.FrozenGroupBreakdown row = FreezeStudentResponse.FrozenGroupBreakdown.builder()
            .groupId(sg.getGroup() != null ? sg.getGroup().getId() : null)
            .groupName(groupName(sg))
            .lessonsAttended(lessons)
            .lessonsUsed(lessons)
            .lessonPrice(isPerLesson(sg) ? EnrollmentPricing.effectiveLessonPrice(sg) : BigDecimal.ZERO)
            .balance(balanceAfter)
            .build();
        return FreezeStudentResponse.builder()
            .studentId(sg.getStudent() != null ? sg.getStudent().getId() : null)
            .totalBalance(balanceAfter)
            .groups(new ArrayList<>(List.of(row)))
            .freezeDate(plan.freezeDate())
            .studentGroupId(sg.getId())
            .refundLines(plan.lines())
            .refundTotal(Money.normalize(plan.refundTotal()))
            .balanceBefore(Money.normalize(plan.balanceBefore()))
            .balanceAfter(balanceAfter)
            .debtAfter(Money.normalize(plan.after().debt()))
            .statusAfter(statusAfter != null ? statusAfter.name() : null)
            .studentStatusAfter(allFrozen ? StudentStatus.FROZEN.name() : StudentStatus.ACTIVE.name())
            .build();
    }

    /** Preview: SG hali muzlatilmagan — qarz bo'lmasa holat FROZEN bo'ladi (§4.2, qarz ustun). */
    private PaymentStatus frozenStatus(BillingSnapshot after, LocalDate today) {
        PaymentStatus money = statusService.statusOf(after.balance(), after.debtSince(), today);
        return money == PaymentStatus.PAID ? PaymentStatus.FROZEN : money;
    }

    // ════════════════════════════════════════════════════════════════════
    // Muzlatish sanasini o'zgartirish (allaqachon muzlatilgan yozilma)
    // ════════════════════════════════════════════════════════════════════

    /** Bitta davr: eski sana bilan yozilgan muzlatish qaytarimi ({@code oldTxs}) va yangi sana bilan qaytarim. */
    public record FreezeDateLine(BillingPeriod period, BigDecimal oldRefund, BigDecimal newRefund, boolean full,
                                 List<BalanceTransaction> oldTxs) {
    }

    public record FreezeDatePlan(StudentGroup enrollment, LocalDate oldDate, LocalDate newDate, List<FreezeDateLine> lines,
                                 BigDecimal oldTotal, BigDecimal newTotal, BigDecimal balanceBefore,
                                 BillingSnapshot after) {
    }

    /**
     * Yozmasdan: muzlatish sanasi {@code newDate} ga o'zgarsa qaytarim farqi. Eski sana bilan yozilgan muzlatish
     * qaytarimlari ({@link #freezeRefundTxs}) bekor qilinadi deb, har davr yangi sana bilan oddiy muzlatish formulasidan
     * ({@link #freezeRefund}) qayta hisoblanadi. Qoidalar — {@link #validateFrozenFrom}; sana kechroqqa surilsa, oraliq
     * kunlar yozilgan davrlar bilan qoplangan bo'lishi shart (muzlatilgan yozilmaga yangi davr yozilmaydi).
     */
    public FreezeDatePlan planFreezeDateChange(StudentGroup sg, LocalDate newDate, LocalDate today) {
        if (!isFrozen(sg) || sg.getFrozenFrom() == null) {
            throw new ConflictException("freeze.dateChange.notFrozen");
        }
        if (newDate == null) {
            throw CodedException.badRequest("freeze.dateChange.dateRequired");
        }
        LocalDate oldDate = sg.getFrozenFrom();
        if (newDate.equals(oldDate)) {
            throw CodedException.badRequest("freeze.dateChange.same");
        }
        validateFrozenFrom(sg, newDate, today);
        List<BillingPeriod> periods = periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId());
        if (!isPerLesson(sg) && newDate.isAfter(oldDate)) {
            requireBilled(sg, periods, oldDate, newDate);
        }

        Map<Long, List<BalanceTransaction>> byPeriod = freezeRefundTxs(sg.getId(), oldDate);
        List<FreezeDateLine> lines = new ArrayList<>();
        List<FifoDebt.Line> planned = new ArrayList<>();
        for (BillingPeriod p : periods) {
            List<BalanceTransaction> olds = byPeriod.getOrDefault(p.getId(), List.of());
            BigDecimal oldRefund = olds.stream().map(BalanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal prior = Money.nz(p.getRefundedAmount()).subtract(oldRefund).max(BigDecimal.ZERO);
            BigDecimal newRefund = BigDecimal.ZERO;
            if (!isPerLesson(sg) && freezeEligibleBeforeFreeze(p, oldRefund, prior)) {
                newRefund = freezeRefund(p.getPeriodStart(), p.getPeriodEnd(), p.getAmount(), prior, newDate);
            }
            if (oldRefund.signum() == 0 && newRefund.signum() == 0) {
                continue;
            }
            lines.add(new FreezeDateLine(p, oldRefund, newRefund, !p.getPeriodStart().isBefore(newDate), olds));
            for (BalanceTransaction t : olds) {
                planned.add(new FifoDebt.Line(null, t.getAmount().negate(), t.getEffectiveDate(), t.getId()));
            }
            if (newRefund.signum() > 0) {
                planned.add(new FifoDebt.Line(null, newRefund, newDate, refundRelatedTxId(p)));
            }
        }
        BigDecimal oldTotal = lines.stream().map(FreezeDateLine::oldRefund).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal newTotal = lines.stream().map(FreezeDateLine::newRefund).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal before = Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));
        BillingSnapshot after = statusService.snapshotWith(sg, planned, List.of(), today);
        return new FreezeDatePlan(sg, oldDate, newDate, lines, oldTotal, newTotal, before, after);
    }

    @Transactional(readOnly = true)
    public FreezeDatePlan previewFreezeDateChange(Long studentId, Long studentGroupId, Long groupId, LocalDate newDate) {
        StudentGroup sg = resolveFrozen(studentId, studentGroupId, groupId);
        return planFreezeDateChange(sg, newDate, statusService.today());
    }

    /**
     * {@code PATCH /api/students/{id}/freeze-date} (SA/ADMIN, izoh majburiy): muzlatilgan yozilmaning muzlatish sanasi
     * ({@code frozen_from}, {@code exit_date}, {@code leave_date}) o'zgaradi. Eski sana bilan yozilgan muzlatish
     * qaytarimlari REVERSAL bilan bekor qilinadi, yangi sana bilan PERIOD_REFUND yoziladi (asl majburiyatga bog'lanib) —
     * sof farq ledgerda, kassa va to'lovlarga tegilmaydi. O'quvchi holati tarixiga yozuv.
     */
    @Transactional
    public FreezeDatePlan changeFreezeDate(Long studentId, Long studentGroupId, Long groupId, LocalDate newDate,
                                           String note) {
        gate.requireWritable();
        requireBackdateRights(note);
        LocalDate today = statusService.today();
        StudentGroup candidate = resolveFrozen(studentId, studentGroupId, groupId);
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, candidate.getId());
        FreezeDatePlan plan = planFreezeDateChange(sg, newDate, today);
        LocalDate oldDate = plan.oldDate();
        String reversalNote = "Muzlatish sanasi o'zgartirildi: " + oldDate + " → " + newDate;
        for (FreezeDateLine line : plan.lines()) {
            BillingPeriod p = line.period();
            BigDecimal refunded = Money.nz(p.getRefundedAmount());
            for (BalanceTransaction t : line.oldTxs()) {
                ledger.reverse(t, reversalNote);
                refunded = refunded.subtract(t.getAmount());
            }
            if (line.newRefund().signum() > 0) {
                ledger.post(LedgerService.Entry.builder()
                    .enrollment(sg)
                    .type(BalanceTransactionType.PERIOD_REFUND)
                    .amount(line.newRefund())
                    .effectiveDate(newDate)
                    .relatedTxId(refundRelatedTxId(p))
                    .billingPeriodId(p.getId())
                    .note(refundNote(p.getPeriodStart(), p.getPeriodEnd(), line.full()))
                    .build());
                refunded = refunded.add(line.newRefund());
            }
            refunded = refunded.max(BigDecimal.ZERO);
            p.setRefundedAmount(refunded);
            p.setStatus(refunded.signum() == 0 ? BillingPeriodStatus.CHARGED
                : refunded.compareTo(Money.nz(p.getAmount())) >= 0 ? BillingPeriodStatus.REFUNDED
                : BillingPeriodStatus.PARTIALLY_REFUNDED);
            periodRepository.save(p);
        }
        sg.setFrozenFrom(newDate);
        sg.setExitDate(newDate);
        sg.setLeaveDate(newDate);
        studentGroupRepository.save(sg);
        BillingSnapshot after = snapshotService.refresh(sg);
        Student student = sg.getStudent();
        String status = student.getStatus() != null ? student.getStatus().name() : StudentStatus.FROZEN.name();
        history(student, status, status, "FREEZE_DATE_CHANGED",
            "Muzlatish sanasi o'zgartirildi: " + groupName(sg) + ", " + oldDate + " → " + newDate + " | " + note.trim(),
            after.balance());
        log.info("Muzlatish sanasi sg={} {} → {}: qaytarim {} → {}", sg.getId(), oldDate, newDate, plan.oldTotal(),
            plan.newTotal());
        return new FreezeDatePlan(sg, oldDate, newDate, plan.lines(), plan.oldTotal(), plan.newTotal(),
            plan.balanceBefore(), after);
    }

    /**
     * Muzlatish {@code frozenFrom} sanasi bilan yozgan, bekor qilinmagan PERIOD_REFUND lar (davr bo'yicha): oddiy
     * muzlatish, ko'chirilgan davr ta'miri va oldingi sana o'zgartirishi izohlari bilan.
     */
    Map<Long, List<BalanceTransaction>> freezeRefundTxs(Long studentGroupId, LocalDate frozenFrom) {
        List<BalanceTransaction> ledgerRows = transactionRepository.findByStudentGroup_IdOrderByIdAsc(studentGroupId);
        Set<Long> reversed = new HashSet<>();
        for (BalanceTransaction t : ledgerRows) {
            if (t.getType() == BalanceTransactionType.REVERSAL && t.getRelatedTxId() != null) {
                reversed.add(t.getRelatedTxId());
            }
        }
        Map<Long, List<BalanceTransaction>> out = new LinkedHashMap<>();
        for (BalanceTransaction t : ledgerRows) {
            if (t.getType() == BalanceTransactionType.PERIOD_REFUND && t.getBillingPeriodId() != null
                    && frozenFrom.equals(t.getEffectiveDate()) && isFreezeNote(t.getNote()) && !reversed.contains(t.getId())) {
                out.computeIfAbsent(t.getBillingPeriodId(), k -> new ArrayList<>()).add(t);
            }
        }
        return out;
    }

    static boolean isFreezeNote(String note) {
        return note != null && (note.startsWith(NOTE_FREEZE_PARTIAL) || note.startsWith(NOTE_FREEZE_FULL)
            || note.startsWith(NOTE_FREEZE_CARRIED_REPAIR));
    }

    /** Muzlatishdan oldingi holatda muzlatish qaytarardimi ({@link #freezeEligible} — muzlatish qaytarimi olib tashlangan). */
    private static boolean freezeEligibleBeforeFreeze(BillingPeriod p, BigDecimal oldRefund, BigDecimal prior) {
        BigDecimal amount = Money.nz(p.getAmount());
        if (amount.signum() <= 0) {
            return false;
        }
        if (p.carried()) {
            return amount.subtract(prior).signum() > 0;
        }
        return p.getChargeTxId() != null && prior.signum() == 0
            && (p.getStatus() == BillingPeriodStatus.CHARGED || oldRefund.signum() > 0);
    }

    /** {@code [from, to)} kunlari (langardan keyingilari) yozilgan davrlar bilan qoplanganmi — aks holda 409. */
    private static void requireBilled(StudentGroup sg, List<BillingPeriod> periods, LocalDate from, LocalDate to) {
        LocalDate anchor = sg.getPaymentStartDate();
        for (LocalDate d = from; d.isBefore(to); d = d.plusDays(1)) {
            if (anchor != null && d.isBefore(anchor)) {
                continue;
            }
            LocalDate day = d;
            boolean covered = periods.stream().anyMatch(p -> !p.getPeriodStart().isAfter(day)
                && p.getPeriodEnd() != null && !p.getPeriodEnd().isBefore(day));
            if (!covered) {
                throw new ConflictException("freeze.dateChange.unbilled", day);
            }
        }
    }

    /** Muzlatilgan yozilma: {@code studentGroupId} (o'quvchiniki bo'lsin), yoki guruh bo'yicha eng oxirgisi, yoki yagonasi. */
    private StudentGroup resolveFrozen(Long studentId, Long studentGroupId, Long groupId) {
        if (!studentRepository.existsById(studentId)) {
            throw CodedException.notFound("error.student.notFound", studentId);
        }
        List<StudentGroup> frozen = studentGroupRepository.findByStudentId(studentId).stream()
            .filter(sg -> isFrozen(sg) && sg.getFrozenFrom() != null)
            .filter(sg -> studentGroupId == null || studentGroupId.equals(sg.getId()))
            .filter(sg -> groupId == null || (sg.getGroup() != null && groupId.equals(sg.getGroup().getId())))
            .sorted(Comparator.comparing(StudentGroup::getId).reversed())
            .toList();
        if (frozen.isEmpty()) {
            throw new ConflictException("freeze.dateChange.notFrozen");
        }
        if (studentGroupId == null && groupId == null && frozen.size() > 1) {
            throw CodedException.badRequest("payment.group.required");
        }
        return frozen.get(0);
    }

    // ════════════════════════════════════════════════════════════════════
    // Qaytarish — unfreeze (§6.7)
    // ════════════════════════════════════════════════════════════════════

    /**
     * O'sha SG qayta faollashadi (yangi SG yo'q, balans ko'chmaydi). MONTHLY da yangi
     * langar {@code paymentStartDate} dan accrual (§3.6) — bugungacha boshlangan davr
     * darhol yoziladi.
     */
    @Transactional
    public StudentGroup unfreeze(Long studentId, Long groupId, LocalDate paymentStartDate) {
        gate.requireWritable();
        LocalDate today = statusService.today();
        if (studentGroupRepository.findByStudentIdAndGroupIdAndIsActiveTrue(studentId, groupId).isPresent()) {
            throw CodedException.badRequest("student.unfreeze.alreadyActive");
        }
        StudentGroup candidate = studentGroupRepository.findByStudentId(studentId).stream()
            .filter(sg -> sg.getGroup() != null && groupId.equals(sg.getGroup().getId()))
            .filter(EnrollmentLifecycleService::isFrozen)
            .max(Comparator.comparing(StudentGroup::getId))
            .orElseThrow(() -> CodedException.badRequest("student.unfreeze.notFrozen"));

        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, candidate.getId());
        Group group = sg.getGroup();
        long current = studentGroupRepository.countByGroupIdAndIsActiveTrue(group.getId());
        if (group.getMaxStudents() != null && current >= group.getMaxStudents()) {
            throw CodedException.badRequest("group.full", group.getMaxStudents());
        }

        LocalDate anchor = paymentStartDate != null ? paymentStartDate : today;
        if (!isPerLesson(sg)) {
            LocalDate earliest = resumeEarliestAnchor(sg);
            if (anchor.isBefore(earliest)) {
                throw new ConflictException("billing.anchor.overlap", earliest);
            }
        }

        sg.setIsActive(true);
        sg.setFrozenFrom(null);
        sg.setExitReason(null);
        sg.setExitReasonCode(null);
        sg.setExitDate(null);
        sg.setLeaveDate(null);
        sg.setExitNotes(null);
        sg.setPaymentStartDate(anchor);
        studentGroupRepository.save(sg);
        Student student = sg.getStudent();
        String previous = student.getStatus() != null ? student.getStatus().name() : StudentStatus.FROZEN.name();
        accrualService.accrueLocked(sg, today);

        // Faol yozilma bor → ACTIVE (yagona qoida)
        studentStatusService.sync(student);
        history(student, previous, student.getStatus().name(), "UNFROZEN",
            "Muzlatishdan chiqarildi: " + groupName(sg) + ", to'lov " + anchor + " dan", sg.getBalance());
        snapshotService.refresh(sg);
        return sg;
    }

    /**
     * Resume qoidasi (§6.7): muzlatilgan SG qayta ochilganda eng erta ruxsat etilgan langar — {@link #earliestAnchor}
     * (yozilgan davrlar bilan ustma-ust emas) va muzlatilgan kun (undan oldingi kunlar eski davrda qoplangan, muzlatish
     * faqat shu kundan qaytargan). Muzlatishdan chiqarish ({@link #unfreeze}) va muzlatilgan → qayta qo'shilgan
     * juftlikni tenglash ({@link #planMerge}, FROZEN_READD) — bitta qoida. Davr ham, sana ham bo'lmasa {@link LocalDate#MIN}.
     */
    public LocalDate resumeEarliestAnchor(StudentGroup sg) {
        LocalDate earliest = earliestAnchor(sg);
        LocalDate frozenFrom = sg.getFrozenFrom() != null ? sg.getFrozenFrom() : sg.getLeaveDate();
        if (frozenFrom != null && frozenFrom.isAfter(earliest)) {
            earliest = frozenFrom;
        }
        return earliest;
    }

    // ════════════════════════════════════════════════════════════════════
    // Guruhga ko'chirish (§6.8)
    // ════════════════════════════════════════════════════════════════════

    public record Transfer(StudentGroup from, StudentGroup to, BigDecimal moved) {
    }

    /**
     * Eski SG yopiladi, yangisi narx shartlari bilan ochiladi, balans
     * {@code TRANSFER_OUT}/{@code TRANSFER_IN} juftligi bilan to'liq ko'chadi. Langar
     * uzluksiz: yangi SG eski SG ning keyingi hisoblanmagan davridan boshlanadi.
     *
     * <p>Eski SG ning ko'chirish kunini qamragan (joriy) davri yangi SG ga "ko'chirilgan davr" bo'lib yoziladi
     * ({@link #carryCurrentPeriod}, V100): muzlatish, o'qishni tugatish, langar cheklovi va keyingi ko'chirish uni yangi
     * SG ning joriy davri deb ko'radi. Ledger o'zgarmaydi — summa eski SG da olingan, qarz/ortiqcha TRANSFER bilan o'tgan.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Transfer transfer(Long studentId, Long fromGroupId, Group toGroup, StudyFormat format,
                             String exitReason, String exitNote, LocalDate joinDate) {
        gate.requireWritable();
        LocalDate today = statusService.today();
        StudentGroup candidate = studentGroupRepository
            .findByStudentIdAndGroupIdAndIsActiveTrue(studentId, fromGroupId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", fromGroupId));
        StudentGroup from = locks.lockEnrollmentWithStudent(studentId, candidate.getId());
        if (!Boolean.TRUE.equals(from.getIsActive())) {
            throw CodedException.notFound("error.studentGroup.notFound", fromGroupId);
        }
        accrualService.accrueLocked(from, today);
        BillingPeriod current = carrySource(from, today);

        StudentGroup to = studentGroupRepository.save(StudentGroup.builder()
            .student(from.getStudent())
            .group(toGroup)
            .joinDate(joinDate != null ? joinDate : today)
            .paymentType(from.getPaymentType() != null ? from.getPaymentType() : PaymentType.MONTHLY)
            .paymentStartDate(continuedAnchor(from, today))
            .monthlyPriceOverride(from.getMonthlyPriceOverride())
            .discountPercentage(from.getDiscountPercentage())
            .lessonPrice(from.getLessonPrice())
            .isTrial(Boolean.TRUE.equals(from.getIsTrial()))
            // Sinov davom etadi: birinchi kelgan kun ko'chadi (director-dashboard §1.5)
            .trialStartedAt(Boolean.TRUE.equals(from.getIsTrial()) ? from.getTrialStartedAt() : null)
            .studyFormat(format != null ? format : from.getStudyFormat())
            .isActive(true)
            .balance(BigDecimal.ZERO)
            .lessonsAttended(0)
            .build());
        studentGroupRepository.flush();
        // Ikkala SG ham shu tranzaksiyada qulflangan bo'lsin (yangisi hali hech kimga ko'rinmaydi)
        to = locks.lockEnrollmentWithStudent(studentId, to.getId());

        Moved moved = moveBalance(from, to, today);
        if (current != null) {
            carryCurrentPeriod(to, current, moved.in());
        }

        from.setIsActive(false);
        from.setLeaveDate(today);
        from.setExitDate(today);
        from.setExitReason(exitReason != null && !exitReason.isBlank() ? exitReason : EXIT_TRANSFERRED);
        from.setExitReasonCode(ExitReasonCode.TRANSFERRED);
        from.setExitNotes(exitNote);
        studentGroupRepository.save(from);

        accrualService.accrueLocked(to, today);
        snapshotService.refresh(from);
        snapshotService.refresh(to);
        return new Transfer(from, to, moved.amount());
    }

    /**
     * Eski SG ning butun balansi (ledger) yangi SG ga {@code TRANSFER_OUT}/{@code TRANSFER_IN} juftligi bilan ko'chadi;
     * qarz ko'chsa — {@code TRANSFER_IN} eski {@code debtSince} sanasi bilan (FIFO qarz sanasi saqlanadi). Guruhga
     * ko'chirish ({@link #transfer}) va qo'lda ko'chirishni tenglash ({@link #mergeManualTransfer}) — bitta qoida.
     */
    private Moved moveBalance(StudentGroup from, StudentGroup to, LocalDate today) {
        BillingSnapshot fromState = statusService.snapshot(from, today);
        BigDecimal moved = Money.nz(fromState.balance());
        BalanceTransaction in = null;
        if (moved.signum() != 0) {
            BalanceTransaction out = ledger.post(LedgerService.Entry.builder()
                .enrollment(from)
                .type(BalanceTransactionType.TRANSFER_OUT)
                .amount(moved.negate())
                .effectiveDate(today)
                .referenceId(to.getId())
                .note("Ko'chirildi → " + groupName(to))
                .build());
            LocalDate inDate = moved.signum() < 0 && fromState.debtSince() != null ? fromState.debtSince() : today;
            in = ledger.post(LedgerService.Entry.builder()
                .enrollment(to)
                .type(BalanceTransactionType.TRANSFER_IN)
                .amount(moved)
                .effectiveDate(inDate)
                .referenceId(from.getId())
                .relatedTxId(out.getId())
                .note("Ko'chirildi ← " + groupName(from))
                .build());
        }
        return new Moved(moved, in);
    }

    /** {@link #moveBalance} natijasi: ko'chgan summa va yangi SG dagi TRANSFER_IN (summa 0 bo'lsa null). */
    private record Moved(BigDecimal amount, BalanceTransaction in) {
    }

    // ════════════════════════════════════════════════════════════════════
    // Ko'chirilgan davr (V100)
    // ════════════════════════════════════════════════════════════════════

    /**
     * {@code from} ning {@code day} ni qamragan, qaytarilmagan qismi bor davri (o'zi yozgan yoki o'ziga ko'chirilgan) —
     * ko'chirishda yangi SG ga o'tadigan joriy davr. PER_LESSON / sinovda — yo'q.
     */
    public BillingPeriod carrySource(StudentGroup from, LocalDate day) {
        if (isPerLesson(from) || Boolean.TRUE.equals(from.getIsTrial())) {
            return null;
        }
        return periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(from.getId()).stream()
            .filter(p -> !p.getPeriodStart().isAfter(day) && p.getPeriodEnd() != null && !p.getPeriodEnd().isBefore(day))
            .filter(p -> p.getStatus() == BillingPeriodStatus.CHARGED
                || p.getStatus() == BillingPeriodStatus.PARTIALLY_REFUNDED)
            .filter(p -> openAmount(p).signum() > 0)
            .max(Comparator.comparing(BillingPeriod::getPeriodStart))
            .orElse(null);
    }

    /**
     * Manba davrni {@code to} ga ko'chirilgan davr qilib yozadi: o'sha chegaralar, narx, summa va qaytarilgan qism,
     * holat (CHARGED / PARTIALLY_REFUNDED), {@code carried_from_period_id} — manba, {@code carried_tx_id} — TRANSFER_IN.
     * {@code charge_tx_id = null}, ledger yozuvi yo'q. {@code to} da shu boshli davr bo'lsa (UNIQUE) yoki o'z (qaytarilmagan) davri
     * shu kunlar bilan kesishsa — yozilmaydi (null).
     */
    public BillingPeriod carryCurrentPeriod(StudentGroup to, BillingPeriod source, BalanceTransaction transferIn) {
        if (periodRepository.existsByStudentGroupIdAndPeriodStart(to.getId(), source.getPeriodStart())) {
            log.warn("Ko'chirilgan davr yozilmadi: sg={} da {} boshli davr bor (manba davr {})",
                to.getId(), source.getPeriodStart(), source.getId());
            return null;
        }
        BillingPeriod own = periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(to.getId()).stream()
            .filter(p -> !p.carried() && p.getStatus() != BillingPeriodStatus.REFUNDED)
            .filter(p -> p.getPeriodEnd() == null || !p.getPeriodEnd().isBefore(source.getPeriodStart()))
            .filter(p -> !p.getPeriodStart().isAfter(source.getPeriodEnd()))
            .findFirst().orElse(null);
        if (own != null) {
            // o'z davri shu kunlarni allaqachon qoplaydi — ko'chirilgan qator ikki marta qoplash bo'lardi
            log.warn("Ko'chirilgan davr yozilmadi: sg={} ning o'z davri {} ({}–{}) manba davr {} bilan ustma-ust",
                to.getId(), own.getId(), own.getPeriodStart(), own.getPeriodEnd(), source.getId());
            return null;
        }
        BigDecimal refunded = Money.nz(source.getRefundedAmount());
        BillingPeriod carried = periodRepository.save(BillingPeriod.builder()
            .studentGroupId(to.getId())
            .periodStart(source.getPeriodStart())
            .periodEnd(source.getPeriodEnd())
            .fee(source.getFee())
            .discountPercentage(source.getDiscountPercentage())
            .amount(source.getAmount())
            .refundedAmount(refunded)
            .status(refunded.signum() > 0 ? BillingPeriodStatus.PARTIALLY_REFUNDED : BillingPeriodStatus.CHARGED)
            .proratedLessons(source.getProratedLessons())
            .lessonPrice(source.getLessonPrice())
            .manualAmount(Boolean.TRUE.equals(source.getManualAmount()))
            .lessonType(source.getLessonType())
            .dueDate(source.getDueDate())
            .graceUntil(source.getGraceUntil())
            .carriedFromPeriodId(source.getId())
            .carriedTxId(transferIn != null ? transferIn.getId() : null)
            .createdAt(LocalDateTime.now(billingClock))
            .build());
        log.info("Ko'chirilgan davr sg={} davr={} ({}–{}, {}) ← manba davr {} (sg {}), TRANSFER_IN {}", to.getId(),
            carried.getId(), carried.getPeriodStart(), carried.getPeriodEnd(), carried.getAmount(), source.getId(),
            source.getStudentGroupId(), carried.getCarriedTxId());
        return carried;
    }

    /** Davrning qaytarilmagan qismi: {@code amount − refunded_amount} (≥ 0). */
    static BigDecimal openAmount(BillingPeriod p) {
        return Money.nz(p.getAmount()).subtract(Money.nz(p.getRefundedAmount())).max(BigDecimal.ZERO);
    }

    /**
     * Muzlatish qaytaradigan davr: oddiy — CHARGED, PERIOD_CHARGE bilan, summa bor; ko'chirilgan — CHARGED yoki
     * PARTIALLY_REFUNDED, qaytarilmagan qismi bor (manba davr qisman qaytarilgan bo'lishi mumkin).
     */
    static boolean freezeEligible(BillingPeriod p) {
        if (Money.nz(p.getAmount()).signum() <= 0) {
            return false;
        }
        if (p.carried()) {
            return (p.getStatus() == BillingPeriodStatus.CHARGED || p.getStatus() == BillingPeriodStatus.PARTIALLY_REFUNDED)
                && openAmount(p).signum() > 0;
        }
        return p.getStatus() == BillingPeriodStatus.CHARGED && p.getChargeTxId() != null;
    }

    /**
     * Muzlatish qaytarimi formulasi (§6.7): {@code date} dan keyin boshlangan davr — to'liq, {@code date} ni qamragan —
     * kunlar bo'yicha proporsional; avval qaytarilgan ({@code prior}) qism bilan davr summasidan oshmaydi.
     */
    static BigDecimal freezeRefund(LocalDate start, LocalDate end, BigDecimal amount, BigDecimal prior, LocalDate date) {
        if (end.isBefore(date)) {
            return BigDecimal.ZERO;
        }
        boolean full = !start.isBefore(date);
        BigDecimal refund = full ? Money.nz(amount) : Money.proportion(amount,
            ChronoUnit.DAYS.between(date, end) + 1, ChronoUnit.DAYS.between(start, end) + 1);
        BigDecimal open = Money.nz(amount).subtract(Money.nz(prior)).max(BigDecimal.ZERO);
        return refund.min(open);
    }

    /**
     * PERIOD_REFUND qaysi majburiyatga bog'lanadi: oddiy davr — o'z PERIOD_CHARGE i; ko'chirilgan — qarz bilan o'tgan
     * TRANSFER_IN (FIFO'da aynan o'sha qarzni kamaytiradi). Ortiqcha to'lov bilan o'tgan (musbat) TRANSFER_IN ga
     * bog'lanmaydi — u real pul krediti (payroll), qaytarim unga qo'shilmasligi kerak.
     */
    Long refundRelatedTxId(BillingPeriod p) {
        if (p.getChargeTxId() != null) {
            return p.getChargeTxId();
        }
        if (p.getCarriedTxId() == null) {
            return null;
        }
        return transactionRepository.findById(p.getCarriedTxId())
            .filter(t -> Money.nz(t.getAmount()).signum() < 0)
            .map(BalanceTransaction::getId)
            .orElse(null);
    }

    /** Qaytarimni davrga qo'shadi va holatini yangilaydi (to'liq qaytgan — REFUNDED, aks holda PARTIALLY_REFUNDED). */
    static void addRefund(BillingPeriod p, BigDecimal refund) {
        BigDecimal refunded = Money.nz(p.getRefundedAmount()).add(refund);
        p.setRefundedAmount(refunded);
        p.setStatus(refunded.compareTo(Money.nz(p.getAmount())) >= 0
            ? BillingPeriodStatus.REFUNDED : BillingPeriodStatus.PARTIALLY_REFUNDED);
    }

    /** Preview (guruhga ko'chirish, phase6-api §5): ko'chirilsa yangi SG qaysi sanadan hisoblanadi. Hech narsa yozmaydi. */
    public LocalDate transferAnchor(StudentGroup from) {
        return continuedAnchor(from, statusService.today());
    }

    // ════════════════════════════════════════════════════════════════════
    // Qo'lda ko'chirishni transfer'ga tenglash (chiqarish TRANSFERRED + yangi guruhga qo'shish)
    // ════════════════════════════════════════════════════════════════════

    /** REANCHOR — aynan transfer natijasi; REFUND_ONLY — yangi SG da langardan keyin boshlangan davr bor, langar surilmaydi. */
    public enum MergeMode { REANCHOR, REFUND_ONLY }

    /** Yangi SG ning {@code continuedAnchor} dan oldin boshlangan davri va qaytariladigan (hali qaytarilmagan) summasi. */
    public record MergeRefund(BillingPeriod period, BigDecimal refund) {
    }

    /**
     * Qo'lda ko'chirish → transfer tengligi rejasi (yozmaydi). Transfer qoidasi (§6.8): eski SG da yozilgan davrlar o'z
     * joyida qoladi (proratsiya yo'q), yangi SG {@code continuedAnchor(eski, ko'chirish kuni)} dan hisoblanadi, eski SG
     * balansi to'liq ko'chadi. Demak yangi SG ning shu langardan oldin boshlangan davrlari — ikki marta hisob (to'liq
     * qaytariladi), eski SG balansi — ko'chadi.
     *
     * @param credit yangi SG ga tushadigan sof kredit = refundTotal + moved ("ishlatilmagan summa"); ≤ 0 — ko'chadigan pul yo'q
     */
    public record MergePlan(Source source, LocalDate transferDate, LocalDate continuedAnchor, MergeMode mode,
                            boolean reanchor, List<MergeRefund> refunds, BigDecimal refundTotal, BigDecimal moved,
                            BigDecimal credit, LocalDate laterPeriodStart) {
    }

    /** {@link #mergeManualTransfer} natijasi: {@code skipReason == null} — qo'llandi. */
    public record MergeOutcome(MergePlan plan, String skipReason) {
        public boolean applied() {
            return skipReason == null;
        }
    }

    /** Eski SG qachon "ko'chdi": chiqish sanasi (yo'q bo'lsa leave_date, u ham yo'q — bugun). */
    public LocalDate transferDate(StudentGroup from) {
        if (from.getExitDate() != null) {
            return from.getExitDate();
        }
        return from.getLeaveDate() != null ? from.getLeaveDate() : statusService.today();
    }

    /** Juftlik manbasi eski yozilma holatidan: FROZEN sabab bilan muzlatilgan — FROZEN_READD, aks holda TRANSFERRED. */
    public static Source mergeSource(StudentGroup from) {
        return ManualTransferDetectionService.isFrozenExit(from) ? Source.FROZEN_READD : Source.TRANSFERRED;
    }

    /**
     * Yangi SG qaysi sanadan hisoblanishi kerak edi: TRANSFERRED — transfer qoidasi ({@link #continuedAnchor});
     * FROZEN_READD — resume qoidasi ({@link #resumeEarliestAnchor}; muzlatish undan keyingi davrni qaytargan, balans
     * esa muzlatilgan SG da qolgan — resume'da o'sha SG bilan birga davom etardi).
     */
    private LocalDate mergeAnchor(Source source, StudentGroup from, LocalDate day) {
        if (source == Source.FROZEN_READD) {
            LocalDate earliest = resumeEarliestAnchor(from);
            return earliest.equals(LocalDate.MIN) ? day : earliest;
        }
        return continuedAnchor(from, day);
    }

    public MergePlan planMerge(StudentGroup from, StudentGroup to) {
        Source source = mergeSource(from);
        LocalDate day = transferDate(from);
        LocalDate anchor = mergeAnchor(source, from, day);
        List<MergeRefund> refunds = new ArrayList<>();
        LocalDate later = null;
        for (BillingPeriod p : periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(to.getId())) {
            if (p.carried()) {
                continue;   // transfer bilan o'tgan davr — o'z hisobi yo'q, qaytarilmaydi
            }
            if (!p.getPeriodStart().isBefore(anchor)) {
                if (later == null) {
                    later = p.getPeriodStart();
                }
                continue;
            }
            if (p.getStatus() == BillingPeriodStatus.CHARGED || p.getStatus() == BillingPeriodStatus.PARTIALLY_REFUNDED) {
                BigDecimal open = p.getChargeTxId() != null
                    ? Money.nz(p.getAmount()).subtract(Money.nz(p.getRefundedAmount())).max(BigDecimal.ZERO)
                    : BigDecimal.ZERO;
                refunds.add(new MergeRefund(p, open));
            }
        }
        BigDecimal refundTotal = refunds.stream().map(MergeRefund::refund).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal moved = Money.nz(statusService.snapshot(from, statusService.today()).balance());
        // REFUND_ONLY — ustma-ust davr bor VA langardan keyin boshlangan davr ham bor (langarni surib bo'lmaydi).
        // Ustma-ust davr yo'q bo'lsa langar o'zgarmaydi, faqat balans ko'chadi (keyingi davrlar o'z joyida).
        MergeMode mode = later != null && !refunds.isEmpty() ? MergeMode.REFUND_ONLY : MergeMode.REANCHOR;
        boolean reanchor = later == null && !isPerLesson(to)
            && (to.getPaymentStartDate() == null || to.getPaymentStartDate().isBefore(anchor));
        return new MergePlan(source, day, anchor, mode, reanchor, refunds, refundTotal, moved, refundTotal.add(moved),
            later);
    }

    /**
     * Juftlik avtomatik tenglanmaydigan holat (null — mumkin): sinov, PER_LESSON / to'lov turi farqi, muzlatish,
     * billing hold. Aniqlash ({@code ManualTransferDetectionService}) va ta'mirlash shu bitta tekshiruvni ishlatadi.
     */
    public String mergeBlocker(StudentGroup from, StudentGroup to) {
        if (from.getId().equals(to.getId()) || from.getStudent() == null || to.getStudent() == null
                || !from.getStudent().getId().equals(to.getStudent().getId())) {
            return "INVALID_PAIR";
        }
        if (Boolean.TRUE.equals(from.getIsActive())) {
            return "OLD_ACTIVE";
        }
        // FROZEN_READD: eski SG muzlatilgan bo'lishi kutiladi (resume qoidasi); boshqa muzlatish (AUTO_ARCHIVE) — qo'lda
        if (isFrozen(from) && mergeSource(from) != Source.FROZEN_READD) {
            return "OLD_FROZEN";
        }
        if (Boolean.TRUE.equals(from.getIsTrial()) || Boolean.TRUE.equals(to.getIsTrial())) {
            return "TRIAL";
        }
        if (isPerLesson(from) || isPerLesson(to)) {
            return "PER_LESSON";
        }
        if (to.getFrozenFrom() != null) {
            return "NEW_FROZEN";
        }
        if (Boolean.TRUE.equals(to.getBillingHold())) {
            return "BILLING_HOLD";
        }
        return null;
    }

    /**
     * Qo'lda ko'chirishni transfer natijasiga tenglash (REPAIR_MANUAL_TRANSFER). Qadamlar transfer bilan bir xil:
     * yangi SG ning {@code continuedAnchor} dan oldin boshlangan davrlari to'liq qaytariladi ({@code PERIOD_REFUND},
     * davr sanasi bilan, asl charge'ga bog'lanib), langar {@code continuedAnchor} ga suriladi (REANCHOR), eski SG
     * balansi {@link #moveBalance} bilan ko'chadi, yangi SG accrual'i yuritiladi. Kassa va to'lovlarga tegilmaydi.
     * Idempotent: qo'llangandan keyin qayta rejada kredit 0 bo'ladi, bog'lanish ({@code enrollment_transfer_links})
     * bo'lsa darhol o'tkazib yuboriladi.
     *
     * @param allowRefundOnly REFUND_ONLY rejimini ham qo'llash (faqat aniq ko'rsatilgan juftliklar uchun)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public MergeOutcome mergeManualTransfer(Long fromSgId, Long toSgId, boolean allowRefundOnly) {
        gate.requireWritable();
        LocalDate today = statusService.today();
        Long studentId = studentGroupRepository.findStudentIdById(fromSgId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", fromSgId));
        Long toStudentId = studentGroupRepository.findStudentIdById(toSgId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", toSgId));
        if (!studentId.equals(toStudentId) || fromSgId.equals(toSgId)) {
            return new MergeOutcome(null, "INVALID_PAIR");
        }
        StudentGroup from = locks.lockEnrollmentWithStudent(studentId, fromSgId);
        StudentGroup to = locks.lockEnrollmentWithStudent(studentId, toSgId);
        if (transferLinkRepository.existsByOldStudentGroupIdAndNewStudentGroupId(fromSgId, toSgId)) {
            return new MergeOutcome(null, "REPAIRED");
        }
        String blocker = mergeBlocker(from, to);
        if (blocker != null) {
            return new MergeOutcome(null, blocker);
        }
        if (Boolean.TRUE.equals(to.getIsActive())) {
            accrualService.accrueLocked(to, today);
        }
        MergePlan plan = planMerge(from, to);
        if (plan.credit().signum() <= 0) {
            return new MergeOutcome(plan, "NO_LOSS");
        }
        if (plan.mode() == MergeMode.REFUND_ONLY && !allowRefundOnly) {
            return new MergeOutcome(plan, "REFUND_ONLY");
        }

        for (MergeRefund r : plan.refunds()) {
            BillingPeriod p = r.period();
            if (r.refund().signum() > 0) {
                ledger.post(LedgerService.Entry.builder()
                    .enrollment(to)
                    .type(BalanceTransactionType.PERIOD_REFUND)
                    .amount(r.refund())
                    .effectiveDate(p.getPeriodStart())
                    .relatedTxId(p.getChargeTxId())
                    .billingPeriodId(p.getId())
                    .referenceId(from.getId())
                    .note((plan.source() == Source.FROZEN_READD
                            ? "Muzlatishdan qaytish ta'miri: " + p.getPeriodStart() + "–" + p.getPeriodEnd()
                                + " muzlatilgan yozilma (" + groupName(from) + ") bilan ustma-ust"
                            : "Ko'chirish ta'miri: " + p.getPeriodStart() + "–" + p.getPeriodEnd()
                                + " eski guruhda (" + groupName(from) + ") qoplangan")
                        + ", hisob " + plan.continuedAnchor() + " dan")
                    .build());
                p.setRefundedAmount(Money.nz(p.getRefundedAmount()).add(r.refund()));
            }
            p.setStatus(BillingPeriodStatus.REFUNDED);
            periodRepository.save(p);
        }
        if (plan.reanchor()) {
            to.setPaymentStartDate(plan.continuedAnchor());
            studentGroupRepository.save(to);
        }
        // TRANSFERRED: transfer natijasi bilan teng — eski SG ning ko'chirish kunidagi davri yangi SG ga o'tadi (V100)
        BillingPeriod current = plan.source() == Source.TRANSFERRED && plan.mode() == MergeMode.REANCHOR
            ? carrySource(from, plan.transferDate()) : null;
        Moved movedTx = moveBalance(from, to, today);
        BigDecimal moved = movedTx.amount();
        if (current != null) {
            carryCurrentPeriod(to, current, movedTx.in());
        }
        if (Boolean.TRUE.equals(to.getIsActive())) {
            accrualService.accrueLocked(to, today);
        }
        snapshotService.refresh(from);
        snapshotService.refresh(to);
        transferLinkRepository.save(com.crm.entity.EnrollmentTransferLink.builder()
            .studentId(studentId)
            .oldStudentGroupId(fromSgId)
            .newStudentGroupId(toSgId)
            // TRANSFERRED — avvalgi qiymat (mavjud qatorlar bilan bir xil); FROZEN_READD — yangi manba
            .source(plan.source() == Source.FROZEN_READD ? Source.FROZEN_READD.name() : "REPAIR_MANUAL_TRANSFER")
            .mode(plan.mode().name())
            .continuedAnchor(plan.continuedAnchor())
            .refundedAmount(plan.refundTotal())
            .movedAmount(moved)
            .createdAt(LocalDateTime.now(billingClock))
            .build());
        log.info("Qo'lda ko'chirish tenglandi [{}]: sg {} → {} ({}), qaytarim {}, ko'chdi {}, langar {}",
            plan.source(), fromSgId, toSgId, plan.mode(), plan.refundTotal(), moved, plan.continuedAnchor());
        return new MergeOutcome(plan, null);
    }

    /**
     * Yozmasdan: o'quvchi {@code from} dan {@code target} guruhga transfer'siz (qo'lda) qo'shilsa yangi yozilmaga
     * ikki marta tushadigan / ko'chmay qoladigan summa — {@link #planMerge} bilan bir xil qoida: yangi langar
     * {@code newAnchor} dan {@code continuedAnchor} gacha boshlanadigan davrlar (accrual hisobi) + eski SG balansi.
     * Faol {@code from} — "bugun ko'chsa"; yopilgan — o'z chiqish sanasi bilan.
     */
    public MergePlan planProspective(StudentGroup from, Group target, LocalDate newAnchor) {
        LocalDate today = statusService.today();
        LocalDate day = Boolean.TRUE.equals(from.getIsActive()) ? today : transferDate(from);
        LocalDate anchor = continuedAnchor(from, day);
        StudentGroup hypothetical = StudentGroup.builder()
            .student(from.getStudent())
            .group(target)
            .joinDate(newAnchor)
            .paymentStartDate(newAnchor)
            .paymentType(PaymentType.MONTHLY)
            .isTrial(false)
            .isActive(true)
            .discountPercentage(BigDecimal.ZERO)
            .build();
        BigDecimal overlap = BigDecimal.ZERO;
        if (!isPerLesson(from) && anchor.isAfter(newAnchor)) {
            for (AccrualCalculator.DueCharge c : accrualService.plan(hypothetical, anchor.minusDays(1)).charges()) {
                overlap = overlap.add(c.amount());
            }
        }
        BigDecimal moved = Money.nz(statusService.snapshot(from, today).balance());
        return new MergePlan(Source.TRANSFERRED, day, anchor, MergeMode.REANCHOR, anchor.isAfter(newAnchor), List.of(),
            overlap, moved, overlap.add(moved), null);
    }

    /**
     * Yangi SG langari: MONTHLY va sinovda emas — eski SG ning keyingi hisoblanmagan
     * davr boshi (joriy davr eski SG da olingan, ikki marta olinmaydi). Davrlar bo'lmasa —
     * eski langar (kelajakda bo'lsa) yoki bugun.
     */
    private LocalDate continuedAnchor(StudentGroup from, LocalDate today) {
        LocalDate anchor = from.getPaymentStartDate();
        if (isPerLesson(from) || Boolean.TRUE.equals(from.getIsTrial())) {
            return anchor != null && anchor.isAfter(today) ? anchor : today;
        }
        BillingPeriod last = periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(from.getId()).stream()
            .filter(p -> anchor == null || !p.getPeriodStart().isBefore(anchor))
            .max(Comparator.comparing(BillingPeriod::getPeriodStart))
            .orElse(null);
        if (last != null) {
            return last.getPeriodEnd().plusDays(1);
        }
        return anchor != null && anchor.isAfter(today) ? anchor : today;
    }

    // ════════════════════════════════════════════════════════════════════
    // Guruhdan chiqish (§6.10)
    // ════════════════════════════════════════════════════════════════════

    /**
     * SG yopiladi ({@code leaveDate = bugun}); avval bugungacha boshlangan davrlar
     * yoziladi, keyingilari hisoblanmaydi. Joriy davr qaytarilmaydi (§13 #3), balans SG da qoladi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentGroup leave(Long studentId, Long groupId, String exitReason, String exitNotes) {
        return leave(studentId, groupId, exitReason, exitNotes, null);
    }

    /**
     * @param reasonCode director-dashboard §3.4; null bo'lsa {@code exitReason} matnidan
     *                   ({@link ExitReasonCode#fromLegacy}, §7 #12).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentGroup leave(Long studentId, Long groupId, String exitReason, String exitNotes,
                              ExitReasonCode reasonCode) {
        gate.requireWritable();
        LocalDate today = statusService.today();
        StudentGroup candidate = studentGroupRepository
            .findByStudentIdAndGroupIdAndIsActiveTrue(studentId, groupId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", groupId));
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, candidate.getId());
        accrualService.accrueLocked(sg, today);
        com.crm.dashboard.TrialTracking.markClosed(sg);
        sg.setIsActive(false);
        sg.setLeaveDate(today);
        sg.setExitDate(today);
        if (exitReason != null) {
            sg.setExitReason(exitReason);
        }
        sg.setExitReasonCode(reasonCode != null ? reasonCode : ExitReasonCode.fromLegacy(exitReason));
        if (exitNotes != null) {
            sg.setExitNotes(exitNotes);
        }
        studentGroupRepository.save(sg);
        snapshotService.refresh(sg);
        return sg;
    }

    /**
     * Muzlatilgan yozilmani yakunlash (o'quvchi butunlay ketdi — {@code DELETE /api/students/{id}}):
     * u endi "pauza" emas. Ledger, davrlar va balansga tegilmaydi — muzlatishdagi qaytarim o'z
     * joyida; yopilish sanasi muzlatilgan kun ({@code leave_date}) qoladi, sababi yangilanadi.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentGroup closeFrozen(Long studentId, Long studentGroupId, String exitReason, String exitNotes) {
        gate.requireWritable();
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, studentGroupId);
        if (!isFrozen(sg)) {
            throw CodedException.badRequest("student.unfreeze.notFrozen");
        }
        if (sg.getLeaveDate() == null) {
            sg.setLeaveDate(sg.getFrozenFrom() != null ? sg.getFrozenFrom() : statusService.today());
        }
        if (sg.getExitDate() == null) {
            sg.setExitDate(sg.getLeaveDate());
        }
        sg.setIsActive(false);
        sg.setFrozenFrom(null);
        sg.setExitReason(exitReason);
        sg.setExitReasonCode(ExitReasonCode.fromLegacy(exitReason));
        if (exitNotes != null) {
            sg.setExitNotes(exitNotes);
        }
        studentGroupRepository.save(sg);
        snapshotService.refresh(sg);
        return sg;
    }

    // ════════════════════════════════════════════════════════════════════
    // Langarni o'zgartirish (§3.6) — PATCH /payment-start-date
    // ════════════════════════════════════════════════════════════════════

    /**
     * Yangi langar oldingi davrlar bilan ustma-ust tushmasligi kerak — aks holda 409
     * {@code billing.anchor.overlap}. ACCOUNTANT bir davrdan ko'p orqaga sanalay olmaydi (§13 #13).
     */
    @Transactional
    public StudentGroup reanchor(Long studentId, Long groupId, LocalDate anchor, Boolean isTrial) {
        gate.requireWritable();
        if (anchor == null) {
            throw CodedException.badRequest("billing.anchor.required");
        }
        LocalDate today = statusService.today();
        List<StudentGroup> open = studentGroupRepository.findActiveByStudentId(studentId);
        StudentGroup candidate;
        if (groupId != null) {
            candidate = open.stream().filter(sg -> sg.getGroup() != null && groupId.equals(sg.getGroup().getId()))
                .findFirst().orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", groupId));
        } else if (open.size() == 1) {
            candidate = open.get(0);
        } else if (open.isEmpty()) {
            throw CodedException.badRequest("payment.enrollment.required");
        } else {
            throw CodedException.badRequest("payment.group.required");
        }
        if (BillingAuth.hasAnyRole("ACCOUNTANT") && !BillingAuth.hasAnyRole("SUPER_ADMIN", "ADMIN")
                && anchor.isBefore(today.minusMonths(1))) {
            throw CodedException.forbidden("billing.anchor.backdateForbidden");
        }

        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, candidate.getId());
        if (!isPerLesson(sg)) {
            LocalDate earliest = earliestAnchor(sg);
            if (anchor.isBefore(earliest)) {
                throw new ConflictException("billing.anchor.overlap", earliest);
            }
        }
        sg.setPaymentStartDate(anchor);
        if (isTrial != null) {
            boolean wasTrial = Boolean.TRUE.equals(sg.getIsTrial());
            sg.setIsTrial(isTrial);
            // Direktor dashboardi (§3.3): sinov natijasi
            if (wasTrial && !isTrial) {
                com.crm.dashboard.TrialTracking.markConverted(sg, today);
            } else if (!wasTrial && isTrial) {
                com.crm.dashboard.TrialTracking.markTrialAgain(sg);
            }
        }
        studentGroupRepository.save(sg);
        accrualService.accrueLocked(sg, today);
        snapshotService.refresh(sg);
        return sg;
    }

    /**
     * Eng erta ruxsat etilgan langar: oxirgi to'liq hisoblangan davr oxiridan keyin va
     * mavjud davr boshlaridan keyin (UNIQUE(sg, period_start) — qaytarilgan davr qayta
     * yozilmaydi, §3.6).
     */
    LocalDate earliestAnchor(StudentGroup sg) {
        LocalDate earliest = LocalDate.MIN;
        for (BillingPeriod p : periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId())) {
            LocalDate bound = p.getStatus() == BillingPeriodStatus.CHARGED
                ? p.getPeriodEnd().plusDays(1) : p.getPeriodStart().plusDays(1);
            if (bound.isAfter(earliest)) {
                earliest = bound;
            }
        }
        return earliest;
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    /** Muzlatish/oldindan ko'rish uchun: guruh berilsa — o'sha faol SG; aks holda yagona faol SG. */
    private StudentGroup resolveActive(Long studentId, Long groupId) {
        if (!studentRepository.existsById(studentId)) {
            throw CodedException.notFound("error.student.notFound", studentId);
        }
        if (groupId != null) {
            return studentGroupRepository.findByStudentIdAndGroupIdAndIsActiveTrue(studentId, groupId)
                .orElseThrow(() -> CodedException.badRequest("student.freeze.noActiveGroup"));
        }
        List<StudentGroup> active = studentGroupRepository.findActiveByStudentId(studentId).stream()
            .filter(sg -> Boolean.TRUE.equals(sg.getIsActive()))
            .toList();
        if (active.isEmpty()) {
            throw CodedException.badRequest("student.freeze.noActiveGroup");
        }
        if (active.size() > 1) {
            throw CodedException.badRequest("payment.group.required");
        }
        return active.get(0);
    }

    private long otherActive(Long studentId, Long exceptSgId) {
        return studentGroupRepository.findByStudentId(studentId).stream()
            .filter(sg -> Boolean.TRUE.equals(sg.getIsActive()) && !sg.getId().equals(exceptSgId))
            .count();
    }

    /**
     * Yozilma muzlatilganmi — YAGONA ta'rif. SQL ko'rinishi ({@code StudentExitDates.frozen},
     * {@code StudentGroupRepository.findFrozenWithStudentAndGroup}) shu bilan bir xil bo'lishi shart.
     */
    public static boolean isFrozen(StudentGroup sg) {
        return sg.getFrozenFrom() != null
            || (!Boolean.TRUE.equals(sg.getIsActive()) && EXIT_FROZEN.equals(sg.getExitReason()));
    }

    private static boolean isPerLesson(StudentGroup sg) {
        return sg.getPaymentType() == PaymentType.PER_LESSON;
    }

    private static String groupName(StudentGroup sg) {
        return sg.getGroup() != null ? sg.getGroup().getGroupName() : "";
    }

    static String refundNote(LocalDate start, LocalDate end, boolean full) {
        return (full ? NOTE_FREEZE_FULL : NOTE_FREEZE_PARTIAL) + start + "–" + end;
    }

    private void history(Student student, String from, String to, String reason, String notes, BigDecimal balance) {
        StudentStatusHistory h = new StudentStatusHistory();
        h.setStudent(student);
        h.setFromStatus(from);
        h.setToStatus(to);
        h.setReason(reason);
        h.setNotes(notes);
        h.setBalanceSnapshot(balance);
        h.setChangedAt(LocalDateTime.now(billingClock));
        historyRepository.save(h);
    }
}
