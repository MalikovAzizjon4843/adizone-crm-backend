package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.FreezeStudentRequest;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.request.UnfreezeStudentRequest;
import com.crm.dto.response.DebtorsListResponse;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.Group;
import com.crm.entity.GroupScheduleDay;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.repository.BalanceTransactionRepository;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.GroupRepository;
import com.crm.repository.GroupScheduleDayRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.service.AnalyticsService;
import com.crm.service.DashboardService;
import com.crm.service.PaymentService;
import com.crm.service.StudentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Xodimlar shikoyati (2026-12-17):
 * <ul>
 *   <li><b>A</b> — qarzi bor o'quvchi muzlatilsa qarzdorlar ro'yxatida qolardi: endi default holatda ro'yxat va sonda
 *       yo'q ({@code includeFrozen=true} — qo'shiladi), balans o'zgarmaydi, muzlatishdan qaytgach yana ko'rinadi;</li>
 *   <li><b>B</b> — MONTHLY 700 000, dars narxi 60 000, to'lov kuni davr yozilgandan KEYIN "4 dars kelib ketaman",
 *       240 000 to'ladi: o'qishni tugatish sanasi qo'yilsa davr 4 × 60 000 ga qayta hisoblanadi, farq 460 000
 *       PERIOD_REFUND (asl PERIOD_CHARGE ga bog'langan) — qarzdor emas; qo'lda summa varianti ham;</li>
 *   <li><b>C</b> — muzlatishdan qaytishda langar = qaytgan kun (maydon bo'sh — bugun): muzlatilgan vaqt hisoblanmaydi,
 *       qaytarilgan kunlar qayta hisoblanmaydi (ikki marta yo'q), muzlatilgan kundan oldingi langar — 409.</li>
 * </ul>
 *
 * <pre>
 * Dekabr 2026: 1 — seshanba; 7, 14 — dushanba. TOQ (Du/Cho/Ju): 07, 09, 11, 14 → 4 dars.
 * </pre>
 */
class FrozenDebtorsTest extends AbstractBillingIT {

    private static final long FEE = 700_000;
    private static final List<String> TOQ = List.of("MONDAY", "WEDNESDAY", "FRIDAY");

    @Autowired StudentService students;
    @Autowired PaymentService payments;
    @Autowired AccrualService accrual;
    @Autowired BillingJobService jobs;
    @Autowired DebtorService debtors;
    @Autowired DashboardService dashboard;
    @Autowired AnalyticsService analytics;
    @Autowired StudentGroupRepository sgRepo;
    @Autowired GroupRepository groupRepo;
    @Autowired GroupScheduleDayRepository scheduleRepo;
    @Autowired BillingPeriodRepository periodRepo;
    @Autowired BalanceTransactionRepository txRepo;
    @Autowired ObjectMapper objectMapper;

    private record Ids(Long student, Long group, Long sg) {
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Ids enroll(String start) {
        return enrollIn(fixtures.group(fixtures.course(FEE)), start, null);
    }

    private Ids enrollIn(Long group, String start, Long lessonPrice) {
        Long student = fixtures.student();
        Long id = fixtures.enrollment(student, group).start(d(start)).save();
        if (lessonPrice != null) {
            inTx(() -> {
                StudentGroup sg = sgRepo.findById(id).orElseThrow();
                sg.setLessonPrice(BigDecimal.valueOf(lessonPrice));
                sgRepo.save(sg);
            });
        }
        return new Ids(student, group, id);
    }

    private Long toqGroup() {
        Long id = fixtures.group(fixtures.course(FEE));
        inTx(() -> {
            Group g = groupRepo.findById(id).orElseThrow();
            g.setStartDate(d("01.09.2026"));
            groupRepo.save(g);
            for (String day : TOQ) {
                scheduleRepo.save(GroupScheduleDay.builder().group(g).dayOfWeek(day)
                    .startTime("15:30").endTime("17:00").build());
            }
        });
        return id;
    }

    private void accrueOn(Ids ids, String date) {
        clock.setDate(d(date));
        accrual.accrueUpTo(ids.sg(), d(date));
    }

    private void pay(Ids ids, long amount, String date) {
        clock.setDate(d(date));
        fixtures.loginAs(UserRole.ACCOUNTANT);
        PaymentRequest r = new PaymentRequest();
        r.setStudentId(ids.student());
        r.setGroupId(ids.group());
        r.setAmount(BigDecimal.valueOf(amount));
        r.setCashRegisterId(fixtures.cashRegister(false));
        r.setPaymentMethod(PaymentMethod.CASH);
        payments.createPayment(r, null);
    }

    private void freeze(Ids ids, String date) {
        clock.setDate(d(date));
        fixtures.loginAs(UserRole.ADMIN);
        FreezeStudentRequest r = new FreezeStudentRequest();
        r.setGroupId(ids.group());
        students.freezeStudent(ids.student(), r);
    }

    private void unfreeze(Ids ids, String today, String paymentStartDate) {
        clock.setDate(d(today));
        fixtures.loginAs(UserRole.ADMIN);
        UnfreezeStudentRequest r = new UnfreezeStudentRequest();
        r.setGroupId(ids.group());
        r.setPaymentStartDate(paymentStartDate != null ? d(paymentStartDate) : null);
        students.unfreezeStudent(ids.student(), r);
    }

    private StudentGroup sg(Ids ids) {
        return inTx(() -> sgRepo.findById(ids.sg()).orElseThrow());
    }

    private List<BillingPeriod> periods(Ids ids) {
        return inTx(() -> periodRepo.findByStudentGroupIdOrderByPeriodStartAsc(ids.sg()));
    }

    private List<BalanceTransaction> ledger(Ids ids) {
        return inTx(() -> txRepo.findByStudentGroup_IdOrderByIdAsc(ids.sg()));
    }

    private List<Long> debtorIds(DebtorService.Filter filter, String today) {
        return debtors.debtors(filter, d(today)).getStudents().stream()
            .map(DebtorsListResponse.DebtorStudent::getStudentId).toList();
    }

    private static DebtorService.Filter withFrozen() {
        return new DebtorService.Filter(DebtorService.Scope.ACTIVE, null, null, null, null, null, true);
    }

    private JsonNode getJson(String url, String role) throws Exception {
        String body = mvc.perform(get(url).with(user("test-" + role.toLowerCase()).roles(role)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("data");
    }

    // ── A: muzlatilgan qarzdor default ro'yxatda va sonda yo'q ──────────

    @Test
    void a_frozenDebtor_hiddenByDefault_includeFrozenAdds_countsMatch_reappearsAfterUnfreeze() throws Exception {
        Ids frozen = enroll("05.12.2026");
        Ids active = enroll("05.12.2026");
        accrueOn(frozen, "05.12.2026");
        accrueOn(active, "05.12.2026");
        // 10.12 muzlatildi: 10.12–04.01 qaytarildi, 05.12–09.12 uchun qarz qoladi
        freeze(frozen, "10.12.2026");
        BigDecimal refund = Money.proportion(BigDecimal.valueOf(FEE), 26, 31);
        BigDecimal frozenBalance = refund.subtract(BigDecimal.valueOf(FEE));
        assertThat(sg(frozen).getBalance()).isEqualByComparingTo(frozenBalance);
        assertThat(sg(frozen).getPaymentStatus()).isEqualTo(PaymentStatus.OVERDUE);

        clock.setDate(d("12.12.2026"));
        LocalDate today = d("12.12.2026");
        // Default: faqat faol qarzdor; son hamma joyda bir xil
        assertThat(debtorIds(DebtorService.Filter.defaults(), "12.12.2026")).containsExactly(active.student());
        DebtorsListResponse list = debtors.debtors(DebtorService.Filter.defaults(), today);
        assertThat(list.getTotalDebtors()).isEqualTo(1);
        assertThat(list.getTotalDebt()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        assertThat(list.isIncludeFrozen()).isFalse();
        assertThat(list.getFrozenDebtors()).isEqualTo(1);
        assertThat(list.getFrozenDebt()).isEqualByComparingTo(frozenBalance.negate());
        long summary = debtors.debtorSummary(DebtorService.Filter.defaults(), today).totalDebtors();
        long count = debtors.countDebtors(today);
        long dash = inTx(() -> dashboard.getStats().getDebtors());
        long anal = inTx(() -> analytics.getDashboard().getDebtorCount());
        assertThat(List.of(summary, count, dash, anal)).containsOnly(1L);

        // includeFrozen=true — qo'shiladi, qatorda frozen belgisi va sana
        DebtorsListResponse all = debtors.debtors(withFrozen(), today);
        assertThat(all.getTotalDebtors()).isEqualTo(2);
        assertThat(all.isIncludeFrozen()).isTrue();
        DebtorsListResponse.DebtorStudent row = all.getStudents().stream()
            .filter(r -> r.getStudentId().equals(frozen.student())).findFirst().orElseThrow();
        assertThat(row.isFrozen()).isTrue();
        assertThat(row.getFrozenFrom()).isEqualTo(d("10.12.2026"));
        assertThat(row.getDebt()).isEqualByComparingTo(frozenBalance.negate());
        assertThat(row.getGroups()).singleElement().satisfies(g -> {
            assertThat(g.isFrozen()).isTrue();
            assertThat(g.getFrozenFrom()).isEqualTo(d("10.12.2026"));
        });
        assertThat(all.getStudents().stream().filter(r -> r.getStudentId().equals(active.student()))
            .findFirst().orElseThrow().isFrozen()).isFalse();

        // Endpointlar: default / includeFrozen=true, xulosa, direktor ro'yxati
        assertThat(getJson("/api/payments/debtors", "ADMIN").get("totalDebtors").asLong()).isEqualTo(1);
        JsonNode http = getJson("/api/payments/debtors?includeFrozen=true", "ADMIN");
        assertThat(http.get("totalDebtors").asLong()).isEqualTo(2);
        assertThat(http.get("includeFrozen").asBoolean()).isTrue();
        JsonNode sum = getJson("/api/payments/debtors/summary", "ACCOUNTANT");
        assertThat(sum.get("totalDebtors").asLong()).isEqualTo(1);
        assertThat(sum.get("frozenDebtors").asLong()).isEqualTo(1);
        assertThat(getJson("/api/payments/debtors/summary?includeFrozen=true", "ACCOUNTANT")
            .get("totalDebtors").asLong()).isEqualTo(2);
        assertThat(getJson("/api/dashboard/director/debtors", "SUPER_ADMIN").get("totalDebtors").asLong())
            .isEqualTo(1);
        assertThat(getJson("/api/dashboard/director/debtors?includeFrozen=true", "SUPER_ADMIN")
            .get("totalDebtors").asLong()).isEqualTo(2);

        // Hech narsa hisobdan chiqarilmadi — balans va ledger o'zgarmagan
        assertThat(sg(frozen).getBalance()).isEqualByComparingTo(frozenBalance);
        long ledgerRows = ledger(frozen).size();

        // Muzlatishdan qaytgach — yana ro'yxatda (eski qarz + yangi davr)
        unfreeze(frozen, "20.12.2026", null);
        assertThat(debtorIds(DebtorService.Filter.defaults(), "20.12.2026"))
            .containsExactlyInAnyOrder(frozen.student(), active.student());
        assertThat(debtors.countDebtors(d("20.12.2026"))).isEqualTo(2);
        assertThat(ledger(frozen)).hasSize((int) ledgerRows + 1);   // faqat yangi davr PERIOD_CHARGE
    }

    // ── B: davr yozilgandan keyin tugatish sanasi → farq PERIOD_REFUND, qarzdor emas ─

    @Test
    void b_plannedEndAfterCharge_fourLessons_refundsDifference_notDebtor() throws Exception {
        Long group = toqGroup();
        Ids ids = enrollIn(group, "07.11.2026", 60_000L);
        accrueOn(ids, "07.11.2026");
        pay(ids, FEE, "07.11.2026");
        // To'lov kuni: joriy davr 07.12–06.01 700 000 allaqachon yozilgan, o'quvchi 240 000 to'ladi — qarzdor
        accrueOn(ids, "07.12.2026");
        BillingPeriod dec = inTx(() -> periodRepo.findByStudentGroupIdAndPeriodStart(ids.sg(), d("07.12.2026"))
            .orElseThrow());
        assertThat(dec.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        pay(ids, 240_000, "07.12.2026");
        assertThat(sg(ids).getBalance()).isEqualByComparingTo("-460000");
        assertThat(debtorIds(DebtorService.Filter.defaults(), "07.12.2026")).contains(ids.student());

        // "4 dars kelib ketaman": oxirgi dars 14.12 (07, 09, 11, 14)
        mvc.perform(patch("/api/students/" + ids.student() + "/groups/" + ids.sg() + "/planned-end")
                .with(user("test-admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"2026-12-14\",\"comment\":\"4 dars kelib ketadi\"}"))
            .andExpect(status().isOk());

        BillingPeriod after = inTx(() -> periodRepo.findById(dec.getId()).orElseThrow());
        assertThat(after.getAmount()).isEqualByComparingTo("240000");
        assertThat(after.getProratedLessons()).isEqualTo(4);
        assertThat(after.getLessonPrice()).isEqualByComparingTo("60000");
        BalanceTransaction refund = ledger(ids).stream()
            .filter(t -> dec.getId().equals(t.getBillingPeriodId()) && t.getType() == BalanceTransactionType.PERIOD_REFUND)
            .findFirst().orElseThrow();
        assertThat(refund.getAmount()).isEqualByComparingTo("460000");
        assertThat(refund.getRelatedTxId()).isEqualTo(dec.getChargeTxId());
        assertThat(sg(ids).getBalance()).isEqualByComparingTo("0");
        assertThat(sg(ids).getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(debtorIds(DebtorService.Filter.defaults(), "07.12.2026")).doesNotContain(ids.student());

        // 14.12 kuni yopiladi (GRADUATED), keyingi oy davr yozilmaydi, qarz yo'q
        clock.setDate(d("14.12.2026"));
        jobs.runDaily(d("14.12.2026"), "TEST");
        assertThat(sg(ids).getIsActive()).isFalse();
        assertThat(sg(ids).getExitReasonCode()).isEqualTo(ExitReasonCode.GRADUATED);
        clock.setDate(d("07.01.2027"));
        jobs.runDaily(d("07.01.2027"), "TEST");
        assertThat(periods(ids)).extracting(BillingPeriod::getPeriodStart)
            .containsExactly(d("07.11.2026"), d("07.12.2026"));
        assertThat(sg(ids).getBalance()).isEqualByComparingTo("0");
        assertThat(debtorIds(DebtorService.Filter.defaults(), "07.01.2027")).doesNotContain(ids.student());
    }

    @Test
    void b_plannedEndAfterCharge_manualAmount_refundsDifference_notDebtor() throws Exception {
        Long group = toqGroup();
        Ids ids = enrollIn(group, "07.11.2026", null);      // individual dars narxi yo'q (700 000 / 12 = 58 333)
        accrueOn(ids, "07.11.2026");
        pay(ids, FEE, "07.11.2026");
        accrueOn(ids, "07.12.2026");
        pay(ids, 240_000, "07.12.2026");
        assertThat(debtorIds(DebtorService.Filter.defaults(), "07.12.2026")).contains(ids.student());

        mvc.perform(patch("/api/students/" + ids.student() + "/groups/" + ids.sg() + "/planned-end")
                .with(user("test-admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"2026-12-14\",\"manualAmount\":240000,\"comment\":\"4 dars, kelishilgan\"}"))
            .andExpect(status().isOk());

        BillingPeriod dec = inTx(() -> periodRepo.findByStudentGroupIdAndPeriodStart(ids.sg(), d("07.12.2026"))
            .orElseThrow());
        assertThat(dec.getAmount()).isEqualByComparingTo("240000");
        assertThat(dec.getManualAmount()).isTrue();
        assertThat(ledger(ids).stream()
            .filter(t -> dec.getId().equals(t.getBillingPeriodId()) && t.getType() == BalanceTransactionType.PERIOD_REFUND)
            .map(BalanceTransaction::getAmount).toList())
            .singleElement().satisfies(a -> assertThat(a).isEqualByComparingTo("460000"));
        assertThat(sg(ids).getBalance()).isEqualByComparingTo("0");
        assertThat(debtorIds(DebtorService.Filter.defaults(), "07.12.2026")).doesNotContain(ids.student());
    }

    // ── C: muzlatishdan qaytish langari ────────────────────────────────

    @Test
    void c_unfreeze_anchorIsReturnDay_frozenTimeNotBilled_noDoubleCharge() {
        Ids ids = enroll("05.11.2026");
        accrueOn(ids, "05.11.2026");
        pay(ids, FEE, "05.11.2026");
        accrueOn(ids, "05.12.2026");
        pay(ids, FEE, "05.12.2026");
        // 15.12 muzlatildi: 05.12–04.01 davrining 15.12–04.01 qismi (21/31) qaytarildi
        freeze(ids, "15.12.2026");
        BigDecimal refund = Money.proportion(BigDecimal.valueOf(FEE), 21, 31);
        assertThat(sg(ids).getBalance()).isEqualByComparingTo(refund);

        // Muzlatilgan vaqtda davr yozilmaydi
        clock.setDate(d("05.01.2027"));
        jobs.runDaily(d("05.01.2027"), "TEST");
        assertThat(periods(ids)).hasSize(2);

        // Muzlatilgan kundan oldingi langar — 409 (qaytarilmagan kunlar bilan ustma-ust)
        assertThatThrownBy(() -> unfreeze(ids, "10.02.2027", "14.12.2026"))
            .isInstanceOf(CodedException.class)
            .extracting(e -> ((CodedException) e).getCode()).isEqualTo("billing.anchor.overlap");

        // 10.02 qaytdi, sana maydoni bo'sh — langar = bugun (qaytgan kun)
        unfreeze(ids, "10.02.2027", null);
        StudentGroup after = sg(ids);
        assertThat(after.getPaymentStartDate()).isEqualTo(d("10.02.2027"));
        List<BillingPeriod> ps = periods(ids);
        assertThat(ps).extracting(BillingPeriod::getPeriodStart)
            .containsExactly(d("05.11.2026"), d("05.12.2026"), d("10.02.2027"));
        assertThat(ps.get(1).getStatus()).isEqualTo(BillingPeriodStatus.PARTIALLY_REFUNDED);
        assertThat(ps.get(2).getPeriodEnd()).isEqualTo(d("09.03.2027"));
        assertThat(ps.get(2).getAmount()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        // 15.12–09.02 hech qayerda hisoblanmagan; qaytarim ortiqchasi yangi davrga ketadi
        assertThat(after.getBalance()).isEqualByComparingTo(refund.subtract(BigDecimal.valueOf(FEE)));
        assertThat(after.getNextPaymentDate()).isEqualTo(d("10.02.2027"));
        // Keyingi to'lov kunlari — har oyning 10-i
        clock.setDate(d("10.03.2027"));
        jobs.runDaily(d("10.03.2027"), "TEST");
        assertThat(periods(ids)).extracting(BillingPeriod::getPeriodStart).last().isEqualTo(d("10.03.2027"));
    }

    @Test
    void c_unfreeze_returnInsideRefundedPeriod_refundedDaysChargedOnce() {
        Ids ids = enroll("05.11.2026");
        accrueOn(ids, "05.11.2026");
        pay(ids, FEE, "05.11.2026");
        accrueOn(ids, "05.12.2026");
        pay(ids, FEE, "05.12.2026");
        freeze(ids, "15.12.2026");
        BigDecimal refund = Money.proportion(BigDecimal.valueOf(FEE), 21, 31);

        // 25.12 qaytdi (eski davr hali tugamagan): 25.12–04.01 eski davrda qaytarilgan, yangi davrda bir marta
        unfreeze(ids, "25.12.2026", "25.12.2026");
        List<BillingPeriod> ps = periods(ids);
        assertThat(ps).extracting(BillingPeriod::getPeriodStart)
            .containsExactly(d("05.11.2026"), d("05.12.2026"), d("25.12.2026"));
        assertThat(ps.get(2).getAmount()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        // Jami: 05.12–14.12 (700 000 − qaytarim) + 25.12–24.01 (700 000); 15.12–24.12 muzlatilgan — tekin emas, hisobsiz
        BigDecimal charged = ledger(ids).stream()
            .filter(t -> t.getType() == BalanceTransactionType.PERIOD_CHARGE || t.getType() == BalanceTransactionType.PERIOD_REFUND)
            .map(BalanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add).negate();
        assertThat(charged).isEqualByComparingTo(BigDecimal.valueOf(3 * FEE).subtract(refund));
        assertThat(sg(ids).getBalance()).isEqualByComparingTo(refund.subtract(BigDecimal.valueOf(FEE)));
    }
}
