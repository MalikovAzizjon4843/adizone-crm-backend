package com.crm.billing;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.dto.response.GroupEndDateDtos;
import com.crm.dto.response.PlannedEndDtos;
import com.crm.entity.BillingPeriod;
import com.crm.entity.Group;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.StudentStatusHistory;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.PaymentType;
import com.crm.exception.CodedException;
import com.crm.exception.ConflictException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentStatusHistoryRepository;
import com.crm.service.EnrollmentAudit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * O'qishni guruh tugashidan oldin tugatish (V97, buyurtmachi so'rovi 2026-12-13).
 *
 * <p><b>Qoida.</b> {@code student_groups.planned_end_date = P} — o'quvchining oxirgi o'qish kuni. Samarali tugash
 * {@code E = min(P, groups.end_date)} — guruh tugash sanasi qoidasi (V81, R3) bilan bitta formula
 * ({@link AccrualCalculator#periodCharge}):
 * <ul>
 *   <li>{@code E} kuni yoki keyin boshlanadigan davr ochilmaydi;</li>
 *   <li>{@code period_start ≤ E < period_end} bo'lgan davr summasi — qo'lda summa bo'lsa u, aks holda
 *       {@code min(c, darsNarxi × darslar[period_start, E])}; darslar — guruh jadvali, bayramlar, bekor qilingan va
 *       ko'chirilgan darslar bilan ({@link LessonProrationService}); dars narxi — {@link AccrualCalculator#lastLessonPrice};</li>
 *   <li>davr allaqachon yozilgan bo'lsa — farq asl PERIOD_CHARGE ga bog'langan PERIOD_REFUND (kamaysa) yoki
 *       PERIOD_CHARGE (oshsa — masalan sana olib tashlanganda) bilan ({@link LastPeriodRecalcService});
 *       to'lovlar va kassa harakatlariga tegilmaydi;</li>
 *   <li>{@code P} kuni yozilma yopiladi ({@code exit_reason_code = GRADUATED}, {@code leave_date = exit_date = P}):
 *       {@code P ≤ bugun} bo'lsa shu so'rovda, aks holda kunlik billing job'da. Ortiqcha to'lov balansda qoladi.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlannedEndService {

    public static final String SOURCE_LESSON_PRICE = "LESSON_PRICE";
    public static final String SOURCE_MONTHLY_DIVIDED = "MONTHLY_DIVIDED";

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final BillingStatusService statusService;
    private final BillingLocks locks;
    private final BillingGate gate;
    private final AccrualService accrualService;
    private final LastPeriodRecalcService recalcService;
    private final LessonProrationService prorationService;
    private final BillingSnapshotService snapshotService;
    private final BillingPeriodRepository periodRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final StudentStatusHistoryRepository historyRepository;

    // ── Preview (faqat o'qiydi) ─────────────────────────────────────────

    @Transactional(readOnly = true)
    public PlannedEndDtos.Preview preview(Long studentId, Long studentGroupId, LocalDate date, BigDecimal manualAmount) {
        StudentGroup sg = studentGroupRepository.findById(studentGroupId)
            .filter(x -> x.getStudent() != null && Objects.equals(x.getStudent().getId(), studentId))
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", studentGroupId));
        return compute(sg, date, manualAmount);
    }

    // ── O'rnatish / o'zgartirish / bekor qilish ─────────────────────────

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "StudentGroup",
        summary = "'O''qishni tugatish sanasi'", entityId = "#studentId")
    public PlannedEndDtos.Result apply(Long studentId, Long studentGroupId, LocalDate date, BigDecimal manualAmount,
                                       String comment) {
        gate.requireWritable();
        Long owner = studentGroupRepository.findStudentIdById(studentGroupId)
            .orElseThrow(() -> CodedException.notFound("error.studentGroup.notFound", studentGroupId));
        if (!Objects.equals(owner, studentId)) {
            throw CodedException.notFound("error.studentGroup.notFound", studentGroupId);
        }
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, studentGroupId);
        String note = comment != null && !comment.isBlank() ? comment.trim() : null;
        if (manualAmount != null && note == null) {
            throw CodedException.badRequest("plannedEnd.comment.required");
        }
        PlannedEndDtos.Preview pv = compute(sg, date, manualAmount);
        LocalDate today = pv.today();

        LocalDate oldDate = sg.getPlannedEndDate();
        BigDecimal oldManual = sg.getPlannedEndAmount();
        String oldComment = sg.getPlannedEndComment();
        sg.setPlannedEndDate(date);
        sg.setPlannedEndAmount(date != null && manualAmount != null ? Money.uzs(manualAmount) : null);
        sg.setPlannedEndComment(date != null ? note : null);
        studentGroupRepository.save(sg);

        // Avval yozilgan davr(lar) yangi tugash bilan qayta hisoblanadi, keyin yetishmagan davrlar (yangi qoida bilan)
        List<GroupEndDateDtos.Recalc> recalcs = isMonthly(sg) ? recalcService.apply(sg) : List.of();
        AccrualService.AccrualResult accrued = accrualService.accrueLocked(sg, today);
        List<GroupEndDateDtos.Period> written = accrued.created().stream()
            .map(PlannedEndService::period).toList();

        boolean closeNow = date != null && !date.isAfter(today);
        if (closeNow) {
            close(sg, date, note);
        }

        audit(sg, pv, oldDate, oldManual, oldComment, recalcs, closeNow);
        log.info("Tugatish sanasi sg={} {} → {} (qo'lda {}), qayta hisob {}, yopildi {}", sg.getId(), oldDate, date,
            sg.getPlannedEndAmount(), recalcs.size(), closeNow);
        return new PlannedEndDtos.Result(sg.getId(), studentId, date, sg.getPlannedEndAmount(),
            sg.getPlannedEndComment(), pv.effectiveEndDate(), recalcs, written, closeNow, closeNow ? date : null,
            Money.normalize(Money.nz(sg.getBalance())));
    }

    // ── Kunlik job: sanasi kelgan yozilmalarni yopish ───────────────────

    /**
     * {@code planned_end_date ≤ date} bo'lgan faol yozilmani yopadi (o'z tranzaksiyasida, student → yozilma qulfi):
     * avval {@code date} gacha yetishmagan davrlar (tugash qoidasi bilan), keyin yopish. Qayta chaqiruv — yozilma endi
     * faol emas, {@code false}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean closeDueInNewTransaction(Long studentGroupId, LocalDate date) {
        gate.requireWritable();
        Long studentId = studentGroupRepository.findStudentIdById(studentGroupId)
            .orElseThrow(() -> new ResourceNotFoundException("StudentGroup", studentGroupId));
        StudentGroup sg = locks.lockEnrollmentWithStudent(studentId, studentGroupId);
        LocalDate planned = sg.getPlannedEndDate();
        if (planned == null || planned.isAfter(date) || !Boolean.TRUE.equals(sg.getIsActive())
                || EnrollmentLifecycleService.isFrozen(sg)) {
            return false;
        }
        accrualService.accrueLocked(sg, date);
        close(sg, planned, sg.getPlannedEndComment());
        log.info("Yozilma sg={} o'qishni tugatish sanasi {} bo'yicha yopildi", sg.getId(), planned);
        return true;
    }

    // ── Hisob ────────────────────────────────────────────────────────────

    private PlannedEndDtos.Preview compute(StudentGroup sg, LocalDate date, BigDecimal manualAmount) {
        LocalDate today = statusService.today();
        validateState(sg);
        Group group = sg.getGroup();
        LocalDate groupEnd = group != null ? group.getEndDate() : null;
        List<BillingPeriod> periods = sg.getId() != null
            ? periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(sg.getId()) : List.of();
        validateDate(sg, date, groupEnd, periods);

        List<String> warnings = new ArrayList<>();
        boolean monthly = isMonthly(sg);
        if (sg.getPaymentType() == PaymentType.PER_LESSON) {
            warnings.add("PER_LESSON");
        } else if (Boolean.TRUE.equals(sg.getIsTrial())) {
            warnings.add("TRIAL");
        }
        if (date != null && groupEnd != null && groupEnd.isBefore(date)) {
            warnings.add("GROUP_ENDS_EARLIER");
        }
        LocalDate end = AccrualCalculator.effectiveEnd(groupEnd, date);
        AccrualCalculator.LastTerms terms = new AccrualCalculator.LastTerms(sg.getLessonPrice(),
            date != null ? manualAmount : null);
        AccrualCalculator.Proration proration = prorationService.forEnrollment(sg);

        PlannedEndDtos.LastPeriod last = monthly && end != null ? lastPeriod(sg, periods, end, terms, proration) : null;
        if (monthly && date != null && last == null) {
            warnings.add("NO_PERIOD");
        }
        if (last != null && last.lessons() == null) {
            warnings.add("NO_SCHEDULE");
        }
        if (manualAmount != null) {
            validateManual(date, manualAmount, monthly, last);
        }

        List<GroupEndDateDtos.Recalc> recalcs = monthly
            ? recalcService.plan(sg, groupEnd, date, terms) : List.of();
        AccrualCalculator.State state = AccrualCalculator.State.of(sg).withPlannedEnd(date, terms.manualAmount());
        List<GroupEndDateDtos.Period> planned = accrualService.plan(sg, today, state).charges().stream()
            .map(c -> new GroupEndDateDtos.Period(c.periodStart(), c.periodEnd(), Money.normalize(c.amount()),
                c.proratedLessons(), c.lessonPrice() != null ? Money.normalize(c.lessonPrice()) : null))
            .toList();

        BigDecimal before = Money.nz(sg.getBalance());
        BigDecimal after = before;
        for (GroupEndDateDtos.Recalc r : recalcs) {
            after = after.subtract(r.diff());
        }
        for (GroupEndDateDtos.Period p : planned) {
            after = after.subtract(p.amount());
        }
        Student s = sg.getStudent();
        return new PlannedEndDtos.Preview(sg.getId(), s != null ? s.getId() : null,
            s != null ? EnrollmentAudit.fullName(s) : null, group != null ? group.getId() : null,
            group != null ? group.getGroupName() : null,
            sg.getPaymentType() != null ? sg.getPaymentType().name() : PaymentType.MONTHLY.name(), today,
            sg.getPlannedEndDate(), sg.getPlannedEndAmount(), date, groupEnd, end,
            date != null && !date.isAfter(today), last, recalcs, planned, Money.normalize(before),
            Money.normalize(after), warnings);
    }

    /**
     * {@code end} tushadigan davr: yozilgan (CHARGED, migratsiyadan emas) bo'lsa — u; aks holda langar panjarasi bo'yicha
     * keyingi yoziladigan davrlardan {@code end} ni o'z ichiga olgani (boshi {@code end} dan oldin bo'lsa — R3).
     */
    private PlannedEndDtos.LastPeriod lastPeriod(StudentGroup sg, List<BillingPeriod> periods, LocalDate end,
                                                 AccrualCalculator.LastTerms terms,
                                                 AccrualCalculator.Proration proration) {
        LocalDate anchor = sg.getPaymentStartDate();
        BillingPeriod written = null;
        for (BillingPeriod p : periods) {
            if (p.getStatus() == BillingPeriodStatus.CHARGED && p.getMigrationRunId() == null
                    && !p.getPeriodStart().isAfter(end) && p.getPeriodEnd() != null && !p.getPeriodEnd().isBefore(end)) {
                written = p;
            }
        }
        // Ko'chirilgan davr (V100) langardan oldin turadi — yozilgan davr topilsa langar tekshirilmaydi
        if (written == null && (anchor == null || end.isBefore(anchor))) {
            return null;
        }
        LocalDate start;
        LocalDate periodEnd;
        if (written != null) {
            start = written.getPeriodStart();
            periodEnd = written.getPeriodEnd();
        } else {
            List<BillingCalendar.Span> spans = periods.stream()
                .map(p -> new BillingCalendar.Span(p.getPeriodStart(), p.getPeriodEnd())).toList();
            start = BillingCalendar.firstUnbilledStart(anchor, spans);
            for (int i = 0; i < 10_000 && BillingCalendar.endOf(anchor, start).isBefore(end); i++) {
                start = BillingCalendar.following(anchor, start);
            }
            if (!start.isBefore(end)) {
                return null;   // R3: tugash kuni yoki keyin boshlanadigan davr ochilmaydi
            }
            periodEnd = BillingCalendar.endOf(anchor, start);
        }

        BigDecimal fee = written != null && written.getFee() != null ? written.getFee() : EnrollmentPricing.monthlyFee(sg);
        BigDecimal d = written != null && written.getFee() != null
            ? EnrollmentPricing.validDiscount(written.getDiscountPercentage()) : EnrollmentPricing.discount(sg);
        BigDecimal c = Money.discounted(fee, d);
        boolean prorated = AccrualCalculator.isLastPeriod(end, start, periodEnd);
        LocalDate billedUntil = prorated ? end : periodEnd;
        List<LocalDate> days = proration.lessonDays(start, billedUntil);
        Integer lessons = days != null ? days.size() : null;
        int lpm = proration.lessonsPerMonth();
        BigDecimal lessonPrice = AccrualCalculator.lastLessonPrice(c, d, terms.lessonPriceBase(), lpm);
        String source = terms.lessonPriceBase() != null && terms.lessonPriceBase().signum() > 0
            ? SOURCE_LESSON_PRICE : SOURCE_MONTHLY_DIVIDED;
        BigDecimal byLessons = lessons != null ? lessonPrice.multiply(BigDecimal.valueOf(lessons)) : null;
        AccrualCalculator.DueCharge due = AccrualCalculator.periodCharge(start, periodEnd, fee, d, end, proration, terms);
        BigDecimal current = written != null
            ? Money.nz(written.getAmount())
            : AccrualCalculator.charge(AccrualCalculator.State.of(sg), start, periodEnd, proration).amount();
        if (written != null && written.carried() && due.amount().compareTo(current) > 0) {
            due = new AccrualCalculator.DueCharge(due.periodStart(), due.periodEnd(), due.fee(), due.discountPercentage(),
                current, due.proratedLessons(), due.lessonPrice(), due.manual());   // ko'chirilgan davr oshirilmaydi
        }
        BigDecimal diff = due.amount().subtract(current);
        String action = written == null ? "PLANNED" : diff.signum() < 0 ? "REFUND" : diff.signum() > 0 ? "CHARGE" : "NONE";
        return new PlannedEndDtos.LastPeriod(written != null ? written.getId() : null, start, periodEnd, billedUntil,
            written != null, prorated, days, lessons, lpm, Money.normalize(fee), d, Money.normalize(lessonPrice), source,
            Money.normalize(c), byLessons != null ? Money.normalize(byLessons) : null,
            terms.manualAmount() != null ? Money.normalize(Money.uzs(terms.manualAmount())) : null,
            Money.normalize(due.amount()), Money.normalize(current), Money.normalize(diff), action);
    }

    // ── Validatsiya ─────────────────────────────────────────────────────

    /** Faqat faol, muzlatilmagan yozilma — aks holda 409 {@code plannedEnd.notActive}. */
    private static void validateState(StudentGroup sg) {
        if (!Boolean.TRUE.equals(sg.getIsActive()) || EnrollmentLifecycleService.isFrozen(sg)) {
            throw new ConflictException("plannedEnd.notActive");
        }
    }

    /**
     * {@code date ≥ join_date}; {@code date ≤ groups.end_date}; {@code date ≥} oxirgi yozilgan (qaytarilmagan) davr boshi —
     * undan keyingi davrni butunlay qaytarish bu oqimda yo'q.
     */
    private static void validateDate(StudentGroup sg, LocalDate date, LocalDate groupEnd, List<BillingPeriod> periods) {
        if (date == null) {
            return;
        }
        if (sg.getJoinDate() != null && date.isBefore(sg.getJoinDate())) {
            throw CodedException.badRequest("plannedEnd.beforeJoin", date.format(FMT), sg.getJoinDate().format(FMT));
        }
        if (groupEnd != null && date.isAfter(groupEnd)) {
            throw CodedException.badRequest("plannedEnd.afterGroupEnd", date.format(FMT), groupEnd.format(FMT));
        }
        LocalDate lastStart = periods.stream()
            .filter(p -> p.getStatus() != BillingPeriodStatus.REFUNDED)
            .map(BillingPeriod::getPeriodStart)
            .max(LocalDate::compareTo).orElse(null);
        if (lastStart != null && date.isBefore(lastStart)) {
            throw CodedException.badRequest("plannedEnd.beforeCurrentPeriod", date.format(FMT), lastStart.format(FMT));
        }
    }

    /** Qo'lda summa: sana bilan, MONTHLY (sinovsiz), oxirgi davr bor va summa {@code ≤ c}. */
    private static void validateManual(LocalDate date, BigDecimal manual, boolean monthly,
                                       PlannedEndDtos.LastPeriod last) {
        if (manual.signum() < 0) {
            throw CodedException.badRequest("plannedEnd.manualAmount.negative");
        }
        if (date == null) {
            throw CodedException.badRequest("plannedEnd.manualAmount.noDate");
        }
        if (!monthly) {
            throw CodedException.badRequest("plannedEnd.manualAmount.notMonthly");
        }
        if (last == null || !last.prorated()) {
            throw CodedException.badRequest("plannedEnd.manualAmount.noPeriod");
        }
        if (Money.uzs(manual).compareTo(last.fullAmount()) > 0) {
            throw CodedException.badRequest("plannedEnd.manualAmount.tooLarge",
                AccrualService.groupedSum(manual), AccrualService.groupedSum(last.fullAmount()));
        }
    }

    // ── Yopish ───────────────────────────────────────────────────────────

    /** Yozilma {@code date} kuni yopiladi; balans yozilmada qoladi (guruhdan chiqish qoidasi, §6.10). */
    private void close(StudentGroup sg, LocalDate date, String note) {
        Student student = sg.getStudent();
        String before = student != null && student.getStatus() != null ? student.getStatus().name() : null;
        com.crm.dashboard.TrialTracking.markClosed(sg);
        sg.setIsActive(false);
        sg.setLeaveDate(date);
        sg.setExitDate(date);
        sg.setExitReason(ExitReasonCode.GRADUATED.name());
        sg.setExitReasonCode(ExitReasonCode.GRADUATED);
        if (note != null && sg.getExitNotes() == null) {
            sg.setExitNotes(note);
        }
        studentGroupRepository.save(sg);
        snapshotService.refresh(sg);   // o'quvchi holati ham (boshqa faol yozilma qolmasa — StudentStatusService)
        if (student != null) {
            StudentStatusHistory history = new StudentStatusHistory();
            history.setStudent(student);
            history.setFromStatus(before != null ? before : "ACTIVE");
            history.setToStatus(student.getStatus() != null ? student.getStatus().name() : before);
            history.setReason("O'qishni tugatdi (" + date.format(FMT) + ")"
                + (sg.getGroup() != null ? ": " + sg.getGroup().getGroupName() : ""));
            history.setNotes(note);
            history.setChangedAt(LocalDateTime.now());
            historyRepository.save(history);
        }
    }

    // ── Audit ────────────────────────────────────────────────────────────

    private static void audit(StudentGroup sg, PlannedEndDtos.Preview pv, LocalDate oldDate, BigDecimal oldManual,
                              String oldComment, List<GroupEndDateDtos.Recalc> recalcs, boolean closed) {
        Student student = sg.getStudent();
        String groupName = sg.getGroup() != null ? sg.getGroup().getGroupName() : null;
        if (student != null) {
            AuditContext.entityId(student.getId());
            AuditContext.label(EnrollmentAudit.label(student, groupName));
        }
        AuditContext.change("studentGroupId", null, sg.getId());
        AuditContext.change("group", null, groupName);
        AuditContext.change("plannedEndDate", oldDate, sg.getPlannedEndDate());
        AuditContext.change("manualAmount", oldManual != null ? Money.normalize(oldManual) : null,
            sg.getPlannedEndAmount() != null ? Money.normalize(sg.getPlannedEndAmount()) : null);
        AuditContext.change("comment", oldComment, sg.getPlannedEndComment());
        PlannedEndDtos.LastPeriod last = pv.lastPeriod();
        if (last != null) {
            AuditContext.change("lastPeriod", null, last.start().format(FMT) + "–" + last.billedUntil().format(FMT));
            AuditContext.change("lastPeriodAmount", last.currentAmount(), last.newAmount());
            if (last.lessons() != null) {
                AuditContext.change("lessons", null, last.lessons());
                AuditContext.change("lessonPrice", null, last.lessonPrice());
            }
        }
        BigDecimal refund = BigDecimal.ZERO;
        BigDecimal charge = BigDecimal.ZERO;
        for (GroupEndDateDtos.Recalc r : recalcs) {
            if (r.diff().signum() < 0) {
                refund = refund.add(r.diff().negate());
            } else {
                charge = charge.add(r.diff());
            }
        }
        if (refund.signum() > 0) {
            AuditContext.change("refundAmount", null, Money.normalize(refund));
        }
        if (charge.signum() > 0) {
            AuditContext.change("chargeAmount", null, Money.normalize(charge));
        }
        if (closed) {
            AuditContext.change("exitDate", null, sg.getExitDate());
            AuditContext.change("exitReasonCode", null, ExitReasonCode.GRADUATED.name());
        }
        String who = (student != null ? EnrollmentAudit.fullName(student) : "") + (groupName != null ? " — " + groupName : "");
        String text;
        if (sg.getPlannedEndDate() == null) {
            text = "O'qishni tugatish sanasi bekor qilindi: " + who;
        } else {
            text = "O'qishni tugatish sanasi " + sg.getPlannedEndDate().format(FMT) + ": " + who;
            if (last != null && last.newAmount().compareTo(last.currentAmount()) != 0) {
                text += " (oxirgi davr " + AccrualService.groupedSum(last.currentAmount()) + " → "
                    + AccrualService.groupedSum(last.newAmount()) + (sg.getPlannedEndAmount() != null ? ", qo'lda" : "")
                    + ")";
            }
            if (closed) {
                text += ", yozilma yopildi";
            }
        }
        AuditContext.summary(text);
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private static boolean isMonthly(StudentGroup sg) {
        return (sg.getPaymentType() == null || sg.getPaymentType() == PaymentType.MONTHLY)
            && !Boolean.TRUE.equals(sg.getIsTrial());
    }

    private static GroupEndDateDtos.Period period(BillingPeriod p) {
        return new GroupEndDateDtos.Period(p.getPeriodStart(), p.getPeriodEnd(), Money.normalize(Money.nz(p.getAmount())),
            p.getProratedLessons(), p.getLessonPrice() != null ? Money.normalize(p.getLessonPrice()) : null);
    }
}
