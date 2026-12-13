package com.crm.billing;

import com.crm.entity.StudentGroup;
import com.crm.entity.enums.GroupStatus;
import com.crm.entity.enums.PaymentType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Accrual hisobi — SOF funksiya (DB yozmaydi), docs/design/billing-v2.md §3.2, §3.8.
 * {@code AccrualService.accrueUpTo} (yozadi), to'lov preview'i (§5.2 qadam 3) va
 * migratsiya dry-run'i (§9) aynan shuni ishlatadi — natijalar ajralib ketmaydi.
 */
public final class AccrualCalculator {

    private AccrualCalculator() {
    }

    /** Yozilmaning accrual uchun kerakli holati (entity'dan mustaqil). */
    public record State(
        PaymentType paymentType,
        boolean trial,
        boolean active,
        LocalDate anchor,
        LocalDate frozenFrom,
        LocalDate leaveDate,
        GroupStatus groupStatus,
        BigDecimal fee,
        BigDecimal discountPercentage,
        /** Guruh tugash sanasi — shu kuni yoki keyin boshlanadigan davr ochilmaydi (R3, §14.3). null — cheklovsiz. */
        LocalDate groupEndDate,
        /** O'quvchining o'qishni tugatish sanasi (V97) — guruh tugash sanasi bilan bir xil qoida; null — yo'q. */
        LocalDate plannedEndDate,
        /** Yozilmaning individual dars narxi ({@code student_groups.lesson_price}, chegirmasiz); null — oylik / darslar. */
        BigDecimal lessonPriceBase,
        /** Oxirgi davr summasi qo'lda ({@code student_groups.planned_end_amount}); null — darslar bo'yicha. */
        BigDecimal manualLastAmount) {

        /** Tugatish sanasi va oxirgi davr shartlarisiz. */
        public State(PaymentType paymentType, boolean trial, boolean active, LocalDate anchor, LocalDate frozenFrom,
                     LocalDate leaveDate, GroupStatus groupStatus, BigDecimal fee, BigDecimal discountPercentage,
                     LocalDate groupEndDate) {
            this(paymentType, trial, active, anchor, frozenFrom, leaveDate, groupStatus, fee, discountPercentage,
                groupEndDate, null, null, null);
        }

        /** Guruh tugash sanasisiz (eski chaqiruvlar, testlar). */
        public State(PaymentType paymentType, boolean trial, boolean active, LocalDate anchor, LocalDate frozenFrom,
                     LocalDate leaveDate, GroupStatus groupStatus, BigDecimal fee, BigDecimal discountPercentage) {
            this(paymentType, trial, active, anchor, frozenFrom, leaveDate, groupStatus, fee, discountPercentage, null);
        }

        public static State of(StudentGroup sg) {
            return new State(
                sg.getPaymentType() != null ? sg.getPaymentType() : PaymentType.MONTHLY,
                Boolean.TRUE.equals(sg.getIsTrial()),
                Boolean.TRUE.equals(sg.getIsActive()),
                sg.getPaymentStartDate(),
                sg.getFrozenFrom(),
                sg.getLeaveDate(),
                sg.getGroup() != null ? sg.getGroup().getStatus() : null,
                EnrollmentPricing.monthlyFee(sg),
                EnrollmentPricing.discount(sg),
                sg.getGroup() != null ? sg.getGroup().getEndDate() : null,
                sg.getPlannedEndDate(),
                sg.getLessonPrice(),
                sg.getPlannedEndAmount());
        }

        /** Xuddi shu holat, boshqa guruh tugash sanasi bilan (null — cheklovsiz). */
        public State withGroupEndDate(LocalDate end) {
            return new State(paymentType, trial, active, anchor, frozenFrom, leaveDate, groupStatus, fee,
                discountPercentage, end, plannedEndDate, lessonPriceBase, manualLastAmount);
        }

        /** Xuddi shu holat, boshqa tugatish sanasi va qo'lda summa bilan (o'qishni tugatish preview'i). */
        public State withPlannedEnd(LocalDate plannedEnd, BigDecimal manualAmount) {
            return new State(paymentType, trial, active, anchor, frozenFrom, leaveDate, groupStatus, fee,
                discountPercentage, groupEndDate, plannedEnd, lessonPriceBase, manualAmount);
        }

        /** Samarali tugash: guruh tugash sanasi va o'quvchining tugatish sanasidan kichigi ({@link #effectiveEnd}). */
        public LocalDate endDate() {
            return effectiveEnd(groupEndDate, plannedEndDate);
        }

        public LastTerms lastTerms() {
            return new LastTerms(lessonPriceBase, manualLastAmount);
        }
    }

    /** Ikki tugash sanasidan kichigi (null — cheklovsiz). */
    public static LocalDate effectiveEnd(LocalDate groupEnd, LocalDate plannedEnd) {
        if (groupEnd == null) {
            return plannedEnd;
        }
        if (plannedEnd == null) {
            return groupEnd;
        }
        return plannedEnd.isBefore(groupEnd) ? plannedEnd : groupEnd;
    }

    /** Yozilmaning samarali tugash sanasi: guruh {@code end_date} va {@code planned_end_date} dan kichigi. */
    public static LocalDate effectiveEnd(StudentGroup sg) {
        return effectiveEnd(sg.getGroup() != null ? sg.getGroup().getEndDate() : null, sg.getPlannedEndDate());
    }

    /**
     * Oxirgi davr shartlari (V97): {@code lessonPriceBase} — yozilmaning individual dars narxi (chegirmasiz, > 0 bo'lsa
     * u olinadi), {@code manualAmount} — qo'lda belgilangan summa (darslar hisobining o'rniga).
     */
    public record LastTerms(BigDecimal lessonPriceBase, BigDecimal manualAmount) {
        public static final LastTerms NONE = new LastTerms(null, null);

        public static LastTerms of(StudentGroup sg) {
            return new LastTerms(sg.getLessonPrice(), sg.getPlannedEndAmount());
        }
    }

    /**
     * Hisoblanishi kerak bo'lgan bitta davr. {@code amount} — {@code c}, 0 bo'lishi mumkin (d = 100); oxirgi davrda
     * (guruh shu davr ichida tugaydi) — darslar bo'yicha, {@code proratedLessons} va {@code lessonPrice} bilan
     * (to'liq davrda ikkalasi null).
     */
    public record DueCharge(
        LocalDate periodStart,
        LocalDate periodEnd,
        BigDecimal fee,
        BigDecimal discountPercentage,
        BigDecimal amount,
        Integer proratedLessons,
        BigDecimal lessonPrice,
        /** Summa qo'lda belgilangan (V97). */
        boolean manual) {

        /** To'liq davr. */
        public DueCharge(LocalDate periodStart, LocalDate periodEnd, BigDecimal fee, BigDecimal discountPercentage,
                         BigDecimal amount) {
            this(periodStart, periodEnd, fee, discountPercentage, amount, null, null, false);
        }

        /** Darslar bo'yicha davr. */
        public DueCharge(LocalDate periodStart, LocalDate periodEnd, BigDecimal fee, BigDecimal discountPercentage,
                         BigDecimal amount, Integer proratedLessons, BigDecimal lessonPrice) {
            this(periodStart, periodEnd, fee, discountPercentage, amount, proratedLessons, lessonPrice, false);
        }

        public boolean prorated() {
            return proratedLessons != null;
        }
    }

    /**
     * Oxirgi davr darslari (buyurtmachi qoidasi 2026-10-10): oyiga darslar soni (sozlama
     * {@code billing.lessons_per_month}) va guruh jadvali bo'yicha darslar. {@code LessonProrationService} beradi.
     */
    public interface Proration {

        int lessonsPerMonth();

        /** {@code [from, to]} (ikkala chet kiradi) dagi darslar; guruh jadvalsiz — null (oxirgi davr ham to'liq c). */
        Integer lessons(LocalDate from, LocalDate to);

        /** {@code [from, to]} dagi dars kunlari (preview uchun); jadvalsiz — null. */
        default java.util.List<LocalDate> lessonDays(LocalDate from, LocalDate to) {
            return null;
        }

        /** Jadval ma'lumotisiz (sof hisob testlari): oxirgi davr ham to'liq {@code c}. */
        Proration NONE = new Proration() {
            @Override
            public int lessonsPerMonth() {
                return 12;
            }

            @Override
            public Integer lessons(LocalDate from, LocalDate to) {
                return null;
            }
        };
    }

    /** Oxirgi davr: {@code period_start ≤ end_date < period_end} ({@code periodEnd} — davrning oxirgi kuni). */
    public static boolean isLastPeriod(LocalDate groupEnd, LocalDate periodStart, LocalDate periodEnd) {
        return groupEnd != null && periodStart != null && periodEnd != null
            && !periodStart.isAfter(groupEnd) && groupEnd.isBefore(periodEnd);
    }

    /**
     * Bitta MONTHLY davr summasi — YAGONA formula (accrual, to'lov preview'i, kutilayotgan, keyingi to'lov, end_date
     * preview'i, yozilgan davrni qayta hisoblash). {@code fee} / {@code discount} — davr narxi (yozilgan davrda —
     * o'sha paytdagisi). {@code c = discounted(fee, d)}; oxirgi davrda
     * {@code min(c, uzs(c / lessonsPerMonth) × darslar[period_start, end_date])} ({@link EnrollmentPricing});
     * jadvalsiz guruh yoki darslar bo'yicha summa {@code c} dan kam bo'lmasa — to'liq {@code c}.
     */
    public static DueCharge periodCharge(LocalDate start, LocalDate end, BigDecimal fee, BigDecimal discount,
                                         LocalDate groupEnd, Proration proration) {
        return periodCharge(start, end, fee, discount, groupEnd, proration, LastTerms.NONE);
    }

    /**
     * {@link #periodCharge(LocalDate, LocalDate, BigDecimal, BigDecimal, LocalDate, Proration)} — oxirgi davr shartlari
     * bilan (V97). {@code endDate} — samarali tugash ({@link #effectiveEnd}). Oxirgi davrda:
     * <ul>
     *   <li>qo'lda summa bo'lsa — aynan u (darslar soni va dars narxi ma'lumot uchun yoziladi);</li>
     *   <li>aks holda {@code min(c, darsNarxi × darslar[period_start, endDate])}, dars narxi —
     *       {@link #lastLessonPrice}.</li>
     * </ul>
     */
    public static DueCharge periodCharge(LocalDate start, LocalDate end, BigDecimal fee, BigDecimal discount,
                                         LocalDate endDate, Proration proration, LastTerms terms) {
        BigDecimal d = EnrollmentPricing.validDiscount(discount);
        BigDecimal c = Money.discounted(fee, d);
        LastTerms t = terms != null ? terms : LastTerms.NONE;
        if (isLastPeriod(endDate, start, end)) {
            Integer lessons = proration.lessons(start, endDate);
            BigDecimal lessonPrice = lastLessonPrice(c, d, t.lessonPriceBase(), proration.lessonsPerMonth());
            if (t.manualAmount() != null) {
                return new DueCharge(start, end, fee, d, Money.uzs(t.manualAmount()), lessons, lessonPrice, true);
            }
            if (lessons != null) {
                BigDecimal amount = EnrollmentPricing.lastPeriodAmount(c, lessonPrice, lessons);
                if (amount.compareTo(c) < 0) {
                    return new DueCharge(start, end, fee, d, amount, lessons, lessonPrice);
                }
            }
        }
        return new DueCharge(start, end, fee, d, c);
    }

    /**
     * Oxirgi davr dars narxi: yozilmaning individual dars narxi ({@code lesson_price > 0}) chegirma bilan —
     * {@code uzs(lesson_price × (100 − d) / 100)}; aks holda {@code uzs(c / lessonsPerMonth)} ({@code c} — chegirmali
     * oylik). Ikkalasida ham butun so'mga HALF_UP.
     */
    public static BigDecimal lastLessonPrice(BigDecimal c, BigDecimal discount, BigDecimal lessonPriceBase,
                                             int lessonsPerMonth) {
        if (lessonPriceBase != null && lessonPriceBase.signum() > 0) {
            return Money.discounted(lessonPriceBase, discount);
        }
        return EnrollmentPricing.monthlyLessonPrice(c, lessonsPerMonth);
    }

    /** {@link #periodCharge} — yozilmaning joriy narxi, samarali tugash sanasi va oxirgi davr shartlari bilan. */
    public static DueCharge charge(State s, LocalDate start, LocalDate end, Proration proration) {
        return periodCharge(start, end, s.fee(), s.discountPercentage(), s.endDate(), proration, s.lastTerms());
    }

    public record Result(List<DueCharge> charges, boolean catchUpLimitReached) {
        public static Result empty() {
            return new Result(List.of(), false);
        }
    }

    /**
     * <pre>
     * isAccruable(sg, date) =
     *      MONTHLY && !trial
     *   && anchor != null && anchor ≤ date
     *   && frozenFrom == null
     *   && (leaveDate == null || date ≤ leaveDate)
     *   && group.status ∈ {ACTIVE, FORMING}                (§13 #14)
     *   && (end == null || date < end)   end = min(group.endDate, plannedEndDate)  (R3, §14.3, V97;
     *                                    oxirgi davr summasi — darslar bo'yicha, {@link #periodCharge})
     *   && fee > 0
     * </pre>
     * Qo'shimcha: nofaol, lekin {@code leaveDate} siz eski yozilma (nomuvofiq qator)
     * hisoblanmaydi — aks holda u cheksiz davr olardi.
     */
    public static boolean isAccruable(State s, LocalDate date) {
        if (s.paymentType() != PaymentType.MONTHLY || s.trial()) {
            return false;
        }
        if (s.anchor() == null || date.isBefore(s.anchor())) {
            return false;
        }
        if (s.frozenFrom() != null) {
            return false;
        }
        if (s.leaveDate() != null) {
            if (date.isAfter(s.leaveDate())) {
                return false;
            }
        } else if (!s.active()) {
            return false;
        }
        if (s.groupStatus() != GroupStatus.ACTIVE && s.groupStatus() != GroupStatus.FORMING) {
            return false;
        }
        if (s.endDate() != null && !date.isBefore(s.endDate())) {
            return false;
        }
        return s.fee() != null && s.fee().signum() > 0;
    }

    /**
     * {@code asOf} gacha boshlangan, hali hisoblanmagan davrlar (ko'pi bilan
     * {@code maxCatchUp} ta). {@code existingStarts} — shu SG ning
     * {@code billing_periods.period_start} lari (oldingi langardagilari ham).
     */
    public static Result dueCharges(State s, Collection<LocalDate> existingStarts,
                                    LocalDate asOf, int maxCatchUp) {
        if (s.anchor() == null) {
            return Result.empty();
        }
        List<BillingCalendar.Span> spans = existingStarts.stream()
            .filter(st -> !st.isBefore(s.anchor()))
            .map(st -> new BillingCalendar.Span(st, BillingCalendar.endOf(s.anchor(), st)))
            .toList();
        return dueChargesAfter(s, spans, asOf, maxCatchUp);
    }

    /**
     * Davr zanjiri bo'yicha (§14.7, {@link BillingCalendar#firstUnbilledStart}): keyingi davr — oxirgi yozilgan davr
     * oxiridan keyingi kun, oxiri — langar kuni panjarasi bo'yicha. {@code billed} — shu SG ning yozilgan davrlari
     * (saqlangan {@code period_start / period_end}).
     */
    public static Result dueChargesAfter(State s, Collection<BillingCalendar.Span> billed,
                                         LocalDate asOf, int maxCatchUp) {
        return dueChargesAfter(s, billed, asOf, maxCatchUp, Proration.NONE);
    }

    /** {@link #dueChargesAfter(State, Collection, LocalDate, int)} — oxirgi davr darslar bo'yicha ({@code proration}). */
    public static Result dueChargesAfter(State s, Collection<BillingCalendar.Span> billed,
                                         LocalDate asOf, int maxCatchUp, Proration proration) {
        if (s.anchor() == null) {
            return Result.empty();
        }
        Set<LocalDate> existing = new HashSet<>();
        billed.forEach(b -> existing.add(b.start()));

        List<DueCharge> charges = new ArrayList<>();
        int k = 0;
        LocalDate start = BillingCalendar.firstUnbilledStart(s.anchor(), billed);
        while (true) {
            if (start.isAfter(asOf) || !isAccruable(s, start)) {
                return new Result(charges, false);
            }
            if (k >= maxCatchUp) {
                return new Result(charges, true);
            }
            LocalDate end = BillingCalendar.endOf(s.anchor(), start);
            if (!existing.contains(start)) {
                charges.add(charge(s, start, end, proration));
                k++;
            }
            start = end.plusDays(1);
        }
    }
}
