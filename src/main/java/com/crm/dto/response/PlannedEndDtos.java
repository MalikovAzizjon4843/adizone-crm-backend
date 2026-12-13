package com.crm.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * O'qishni guruh tugashidan oldin tugatish (V97): {@code GET …/planned-end/preview} va {@code PATCH …/planned-end}.
 */
public final class PlannedEndDtos {

    private PlannedEndDtos() {
    }

    /**
     * Samarali tugash sanasi tushadigan (oxirgi) davr.
     *
     * @param written         davr allaqachon yozilgan (PERIOD_CHARGE bor)
     * @param billedUntil     hisoblanadigan oraliq oxiri — samarali tugash sanasi (davr {@code [start, billedUntil]} ga
     *                        qisqaradi; {@code end} — langar panjarasidagi chegara, o'zgarmaydi)
     * @param lessonDays      {@code [start, billedUntil]} dagi dars kunlari (jadval, bayramlar, bekor qilingan / ko'chirilgan
     *                        darslar bilan); jadvalsiz guruhda null
     * @param lessonPriceSource {@code LESSON_PRICE} — yozilmaning individual dars narxi; {@code MONTHLY_DIVIDED} —
     *                        chegirmali oylik / {@code lessonsPerMonth}
     * @param fullAmount      to'liq davr summasi {@code c} (chegirmadan keyin)
     * @param byLessons       {@code lessonPrice × lessons} (jadvalsizda null)
     * @param newAmount       yangi davr summasi: qo'lda bo'lsa u, aks holda {@code min(c, byLessons)}
     * @param currentAmount   hozirgi hisob: yozilgan davrda — uning summasi, yozilmaganda — tugatish sanasisiz hisob
     * @param diff            {@code newAmount − currentAmount} (manfiy — qaytariladi)
     * @param action          {@code REFUND} / {@code CHARGE} / {@code NONE} (yozilgan davr), {@code PLANNED} (davr hali
     *                        yozilmagan — yozilganda yangi summa bilan)
     */
    public record LastPeriod(Long periodId, LocalDate start, LocalDate end, LocalDate billedUntil, boolean written,
                             boolean prorated, List<LocalDate> lessonDays, Integer lessons, int lessonsPerMonth,
                             BigDecimal fee, BigDecimal discountPercentage, BigDecimal lessonPrice,
                             String lessonPriceSource, BigDecimal fullAmount, BigDecimal byLessons,
                             BigDecimal manualAmount, BigDecimal newAmount, BigDecimal currentAmount, BigDecimal diff,
                             String action) {
    }

    /**
     * Dry-run. {@code date = null} — bekor qilish preview'i. {@code effectiveEndDate = min(date, groupEndDate)}.
     * {@code closesNow} — sana bugun yoki o'tgan: yozilma shu so'rovda yopiladi; aks holda kunlik job o'sha kuni yopadi.
     * {@code warnings}: {@code PER_LESSON}, {@code TRIAL} (davr yo'q — faqat yopiladi), {@code NO_SCHEDULE} (jadvalsiz —
     * oxirgi davr to'liq), {@code GROUP_ENDS_EARLIER} (guruh tugash sanasi oldinroq), {@code NO_PERIOD} (sana langardan
     * oldin yoki davr boshiga to'g'ri keladi — davr ochilmaydi).
     */
    public record Preview(Long studentGroupId, Long studentId, String studentName, Long groupId, String groupName,
                          String paymentType, LocalDate today, LocalDate currentDate, BigDecimal currentManualAmount,
                          LocalDate date, LocalDate groupEndDate, LocalDate effectiveEndDate, boolean closesNow,
                          LastPeriod lastPeriod, List<GroupEndDateDtos.Recalc> recalculated,
                          List<GroupEndDateDtos.Period> plannedPeriods, BigDecimal balanceBefore,
                          BigDecimal balanceAfter, List<String> warnings) {
    }

    /** {@code PATCH} natijasi: yozilgan farqlar (PERIOD_REFUND / PERIOD_CHARGE), yangi davrlar, yopilish. */
    public record Result(Long studentGroupId, Long studentId, LocalDate date, BigDecimal manualAmount, String comment,
                         LocalDate effectiveEndDate, List<GroupEndDateDtos.Recalc> recalculated,
                         List<GroupEndDateDtos.Period> periods, boolean closed, LocalDate closedOn,
                         BigDecimal balance) {
    }

    /** Kunlik job: tugatish sanasi kelgan yozilmalar yopildi. */
    public record CloseRun(LocalDate date, int candidates, int closed, List<String> errors) {
    }
}
