package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.GroupRequest;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.response.GroupEndDateDtos;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.Group;
import com.crm.entity.GroupScheduleDay;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.UserRole;
import com.crm.repository.BalanceTransactionRepository;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.GroupRepository;
import com.crm.repository.GroupScheduleDayRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.crm.service.GroupService;
import com.crm.service.PaymentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O'qishni guruh tugashidan oldin tugatish (V97). Buyurtmachi misoli: to'lov kuni har oyning 5-i (langar 05.12.2026),
 * o'quvchi 15.01.2027 da tugatadi — davr 05.01–04.02 o'rniga 05.01–15.01 darslari × dars narxi.
 *
 * <pre>
 * Yanvar 2027: 1 — juma.
 *   TOQ  (Du/Cho/Ju): 06, 08, 11, 13, 15  → 5 dars
 *   JUFT (Se/Pa/Sh) : 05, 07, 09, 12, 14  → 5 dars
 * Oylik 780 000, lessons_per_month 12 → dars narxi 65 000; individual lesson_price 60 000.
 * </pre>
 */
class PlannedEndTest extends AbstractBillingIT {

    private static final long FEE = 780_000;
    private static final List<String> TOQ = List.of("MONDAY", "WEDNESDAY", "FRIDAY");
    private static final List<String> JUFT = List.of("TUESDAY", "THURSDAY", "SATURDAY");

    @Autowired AccrualService accrual;
    @Autowired BillingJobService jobs;
    @Autowired GroupEndDateService endDates;
    @Autowired GroupService groups;
    @Autowired PaymentService payments;
    @Autowired GroupRepository groupRepo;
    @Autowired GroupScheduleDayRepository scheduleRepo;
    @Autowired StudentGroupRepository sgRepo;
    @Autowired StudentRepository studentRepo;
    @Autowired BillingPeriodRepository periodRepo;
    @Autowired BalanceTransactionRepository txRepo;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    private record Sg(Long student, Long group, Long id) {
    }

    // ── fixtures ────────────────────────────────────────────────────────

    private Long group(List<String> days) {
        Long id = fixtures.group(fixtures.course(FEE));
        inTx(() -> {
            Group g = groupRepo.findById(id).orElseThrow();
            g.setStartDate(d("01.09.2026"));
            groupRepo.save(g);
            for (String day : days) {
                scheduleRepo.save(GroupScheduleDay.builder().group(g).dayOfWeek(day)
                    .startTime("15:30").endTime("17:00").build());
            }
        });
        return id;
    }

    private Sg enroll(Long group, Long lessonPrice, String discount) {
        Long student = fixtures.student();
        Long id = fixtures.enrollment(student, group).start(d("05.12.2026")).discount(discount).save();
        if (lessonPrice != null) {
            inTx(() -> {
                StudentGroup sg = sgRepo.findById(id).orElseThrow();
                sg.setLessonPrice(BigDecimal.valueOf(lessonPrice));
                sgRepo.save(sg);
            });
        }
        return new Sg(student, group, id);
    }

    private Sg enroll(Long group) {
        return enroll(group, null, "0");
    }

    private void accrueOn(Sg sg, String date) {
        clock.setDate(d(date));
        accrual.accrueUpTo(sg.id(), d(date));
    }

    private void job(String date) {
        clock.setDate(d(date));
        jobs.runDaily(d(date), "TEST");
    }

    private void pay(Sg sg, long amount, String date) {
        clock.setDate(d(date));
        fixtures.loginAs(UserRole.ACCOUNTANT);
        PaymentRequest r = new PaymentRequest();
        r.setStudentId(sg.student());
        r.setGroupId(sg.group());
        r.setAmount(BigDecimal.valueOf(amount));
        r.setCashRegisterId(fixtures.cashRegister(false));
        r.setPaymentMethod(PaymentMethod.CASH);
        payments.createPayment(r, null);
    }

    private String url(Sg sg) {
        return "/api/students/" + sg.student() + "/groups/" + sg.id() + "/planned-end";
    }

    private ResultActions patchAs(Sg sg, String json, String role) throws Exception {
        return mvc.perform(patch(url(sg)).with(user("test-" + role.toLowerCase()).roles(role))
            .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private JsonNode set(Sg sg, String json) throws Exception {
        String body = patchAs(sg, json, "ADMIN").andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("data");
    }

    private JsonNode preview(Sg sg, String query) throws Exception {
        String body = mvc.perform(get(url(sg) + "/preview" + query).with(user("test-admin").roles("ADMIN")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("data");
    }

    private StudentGroup sg(Sg sg) {
        return inTx(() -> sgRepo.findById(sg.id()).orElseThrow());
    }

    private BillingPeriod period(Sg sg, String start) {
        return inTx(() -> periodRepo.findByStudentGroupIdAndPeriodStart(sg.id(), d(start)).orElseThrow());
    }

    private List<BillingPeriod> periods(Sg sg) {
        return inTx(() -> periodRepo.findByStudentGroupIdOrderByPeriodStartAsc(sg.id()));
    }

    private List<BalanceTransaction> ledgerOf(Long periodId) {
        return inTx(() -> txRepo.findAll()).stream()
            .filter(t -> periodId.equals(t.getBillingPeriodId()))
            .sorted(Comparator.comparing(BalanceTransaction::getId)).toList();
    }

    private long count(String table) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return n != null ? n : 0;
    }

    private static List<String> dates(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static void money(JsonNode node, long expected) {
        assertThat(node).as("summa").isNotNull();
        assertThat(new BigDecimal(node.asText())).isEqualByComparingTo(BigDecimal.valueOf(expected));
    }

    // ── Formula (sof) ───────────────────────────────────────────────────

    @Test
    void formula_lessonPrice_discount_manual() {
        AccrualCalculator.Proration five = new AccrualCalculator.Proration() {
            @Override
            public int lessonsPerMonth() {
                return 12;
            }

            @Override
            public Integer lessons(LocalDate from, LocalDate to) {
                return 5;
            }
        };
        LocalDate s = d("05.01.2027");
        LocalDate e = d("04.02.2027");
        LocalDate end = d("15.01.2027");
        BigDecimal fee = BigDecimal.valueOf(FEE);
        // oylik / 12 = 65 000 × 5
        assertThat(AccrualCalculator.periodCharge(s, e, fee, BigDecimal.ZERO, end, five).amount())
            .isEqualByComparingTo("325000");
        // individual dars narxi 60 000 × 5
        AccrualCalculator.DueCharge lp = AccrualCalculator.periodCharge(s, e, fee, BigDecimal.ZERO, end, five,
            new AccrualCalculator.LastTerms(BigDecimal.valueOf(60_000), null));
        assertThat(lp.amount()).isEqualByComparingTo("300000");
        assertThat(lp.lessonPrice()).isEqualByComparingTo("60000");
        // chegirma 10%: 54 000 × 5 va 702 000 / 12 = 58 500 × 5
        assertThat(AccrualCalculator.periodCharge(s, e, fee, BigDecimal.TEN, end, five,
            new AccrualCalculator.LastTerms(BigDecimal.valueOf(60_000), null)).amount()).isEqualByComparingTo("270000");
        assertThat(AccrualCalculator.periodCharge(s, e, fee, BigDecimal.TEN, end, five).amount())
            .isEqualByComparingTo("292500");
        // qo'lda summa — aynan u, belgili
        AccrualCalculator.DueCharge manual = AccrualCalculator.periodCharge(s, e, fee, BigDecimal.ZERO, end, five,
            new AccrualCalculator.LastTerms(null, BigDecimal.valueOf(200_000)));
        assertThat(manual.amount()).isEqualByComparingTo("200000");
        assertThat(manual.manual()).isTrue();
        assertThat(manual.proratedLessons()).isEqualTo(5);
        // samarali tugash — kichigi
        assertThat(AccrualCalculator.effectiveEnd(d("20.01.2027"), d("15.01.2027"))).isEqualTo(d("15.01.2027"));
        assertThat(AccrualCalculator.effectiveEnd(d("10.01.2027"), d("15.01.2027"))).isEqualTo(d("10.01.2027"));
        assertThat(AccrualCalculator.effectiveEnd(null, null)).isNull();
    }

    // ── 05.01–15.01 misoli: TOQ, oylik / 12 ─────────────────────────────

    @Test
    void toq_example_preview_thenAccrual_thenClose_idempotent() throws Exception {
        Sg sg = enroll(group(TOQ));
        accrueOn(sg, "05.12.2026");
        pay(sg, FEE, "05.12.2026");

        clock.setDate(d("20.12.2026"));
        JsonNode pv = preview(sg, "?date=2027-01-15");
        JsonNode last = pv.get("lastPeriod");
        assertThat(last.get("start").asText()).isEqualTo("2027-01-05");
        assertThat(last.get("billedUntil").asText()).isEqualTo("2027-01-15");
        assertThat(last.get("written").asBoolean()).isFalse();
        assertThat(dates(last.get("lessonDays")))
            .containsExactly("2027-01-06", "2027-01-08", "2027-01-11", "2027-01-13", "2027-01-15");
        assertThat(last.get("lessons").asInt()).isEqualTo(5);
        money(last.get("lessonPrice"), 65_000);
        assertThat(last.get("lessonPriceSource").asText()).isEqualTo(PlannedEndService.SOURCE_MONTHLY_DIVIDED);
        money(last.get("newAmount"), 325_000);
        money(last.get("currentAmount"), FEE);
        money(last.get("diff"), 325_000 - FEE);
        assertThat(last.get("action").asText()).isEqualTo("PLANNED");
        assertThat(pv.get("closesNow").asBoolean()).isFalse();
        // preview hech narsa yozmaydi
        assertThat(sg(sg).getPlannedEndDate()).isNull();

        JsonNode r = set(sg, "{\"date\":\"2027-01-15\"}");
        assertThat(r.get("closed").asBoolean()).isFalse();
        StudentGroup after = sg(sg);
        assertThat(after.getPlannedEndDate()).isEqualTo(d("15.01.2027"));
        // Keyingi to'lov — 05.01 da darslar bo'yicha summa
        assertThat(after.getNextPaymentDate()).isEqualTo(d("05.01.2027"));
        assertThat(after.getNextPaymentAmount()).isEqualByComparingTo("325000");

        job("05.01.2027");
        BillingPeriod jan = period(sg, "05.01.2027");
        assertThat(jan.getAmount()).isEqualByComparingTo("325000");
        assertThat(jan.getProratedLessons()).isEqualTo(5);
        assertThat(jan.getLessonPrice()).isEqualByComparingTo("65000");
        assertThat(jan.getManualAmount()).isFalse();
        assertThat(ledgerOf(jan.getId())).singleElement().satisfies(t -> {
            assertThat(t.getType()).isEqualTo(BalanceTransactionType.PERIOD_CHARGE);
            assertThat(t.getAmount()).isEqualByComparingTo("-325000");
        });
        assertThat(sg(sg).getIsActive()).isTrue();

        job("14.01.2027");
        assertThat(sg(sg).getIsActive()).isTrue();
        job("15.01.2027");
        StudentGroup closed = sg(sg);
        assertThat(closed.getIsActive()).isFalse();
        assertThat(closed.getLeaveDate()).isEqualTo(d("15.01.2027"));
        assertThat(closed.getExitDate()).isEqualTo(d("15.01.2027"));
        assertThat(closed.getExitReasonCode()).isEqualTo(ExitReasonCode.GRADUATED);
        assertThat(closed.getNextPaymentDate()).isNull();

        // Idempotent: job qayta, keyingi oylar — yangi davr yo'q, ledger o'zgarmaydi
        long txBefore = count("balance_transactions");
        job("15.01.2027");
        job("05.02.2027");
        job("05.03.2027");
        assertThat(periods(sg)).extracting(BillingPeriod::getPeriodStart)
            .containsExactly(d("05.12.2026"), d("05.01.2027"));
        assertThat(count("balance_transactions")).isEqualTo(txBefore);
        assertThat(sg(sg).getBalance()).isEqualByComparingTo("-325000");
    }

    // ── JUFT jadval, individual dars narxi, chegirma ────────────────────

    @Test
    void juft_lessonPrice_andDiscount() throws Exception {
        Long g = group(JUFT);
        Sg withPrice = enroll(g, 60_000L, "0");
        Sg withPriceDiscount = enroll(g, 60_000L, "10");
        Sg monthlyDiscount = enroll(g, null, "10");
        clock.setDate(d("20.12.2026"));

        JsonNode last = preview(withPrice, "?date=2027-01-15").get("lastPeriod");
        assertThat(dates(last.get("lessonDays")))
            .containsExactly("2027-01-05", "2027-01-07", "2027-01-09", "2027-01-12", "2027-01-14");
        money(last.get("lessonPrice"), 60_000);
        assertThat(last.get("lessonPriceSource").asText()).isEqualTo(PlannedEndService.SOURCE_LESSON_PRICE);
        money(last.get("newAmount"), 300_000);

        money(preview(withPriceDiscount, "?date=2027-01-15").get("lastPeriod").get("newAmount"), 270_000);
        JsonNode md = preview(monthlyDiscount, "?date=2027-01-15").get("lastPeriod");
        money(md.get("fullAmount"), 702_000);
        money(md.get("lessonPrice"), 58_500);
        money(md.get("newAmount"), 292_500);

        for (Sg sg : List.of(withPrice, withPriceDiscount, monthlyDiscount)) {
            set(sg, "{\"date\":\"2027-01-15\"}");
        }
        job("05.01.2027");
        assertThat(period(withPrice, "05.01.2027").getAmount()).isEqualByComparingTo("300000");
        assertThat(period(withPriceDiscount, "05.01.2027").getAmount()).isEqualByComparingTo("270000");
        assertThat(period(monthlyDiscount, "05.01.2027").getAmount()).isEqualByComparingTo("292500");
    }

    // ── Qo'lda summa ────────────────────────────────────────────────────

    @Test
    void manualAmount_requiresComment_role_andCap() throws Exception {
        Sg sg = enroll(group(TOQ));
        accrueOn(sg, "05.12.2026");
        clock.setDate(d("20.12.2026"));

        patchAs(sg, "{\"date\":\"2027-01-15\",\"manualAmount\":200000}", "ADMIN")
            .andExpect(status().isBadRequest());
        patchAs(sg, "{\"date\":\"2027-01-15\",\"manualAmount\":900000,\"comment\":\"x\"}", "ADMIN")
            .andExpect(status().isBadRequest());
        patchAs(sg, "{\"manualAmount\":200000,\"comment\":\"x\"}", "ADMIN")
            .andExpect(status().isBadRequest());
        patchAs(sg, "{\"date\":\"2027-01-15\",\"manualAmount\":200000,\"comment\":\"x\"}", "ACCOUNTANT")
            .andExpect(status().isForbidden());
        assertThat(sg(sg).getPlannedEndDate()).isNull();

        JsonNode pv = preview(sg, "?date=2027-01-15&manualAmount=200000");
        money(pv.get("lastPeriod").get("newAmount"), 200_000);
        money(pv.get("lastPeriod").get("manualAmount"), 200_000);

        set(sg, "{\"date\":\"2027-01-15\",\"manualAmount\":200000,\"comment\":\"Direktor kelishuvi\"}");
        StudentGroup s = sg(sg);
        assertThat(s.getPlannedEndAmount()).isEqualByComparingTo("200000");
        assertThat(s.getPlannedEndComment()).isEqualTo("Direktor kelishuvi");

        job("05.01.2027");
        BillingPeriod jan = period(sg, "05.01.2027");
        assertThat(jan.getAmount()).isEqualByComparingTo("200000");
        assertThat(jan.getManualAmount()).isTrue();
        assertThat(ledgerOf(jan.getId())).singleElement()
            .satisfies(t -> assertThat(t.getNote()).contains("qo'lda"));

        // Qo'lda summani olib tashlash (sana qoladi) — darslar bo'yicha 325 000, farq +125 000 PERIOD_CHARGE
        clock.setDate(d("06.01.2027"));
        set(sg, "{\"date\":\"2027-01-15\"}");
        BillingPeriod back = period(sg, "05.01.2027");
        assertThat(back.getAmount()).isEqualByComparingTo("325000");
        assertThat(back.getManualAmount()).isFalse();
        List<BalanceTransaction> ledger = ledgerOf(jan.getId());
        assertThat(ledger).hasSize(2);
        assertThat(ledger.get(1).getType()).isEqualTo(BalanceTransactionType.PERIOD_CHARGE);
        assertThat(ledger.get(1).getAmount()).isEqualByComparingTo("-125000");
    }

    // ── Sana davr to'liq hisoblangandan keyin qo'yildi → qisman qaytarim; bekor qilish; kassa ─

    @Test
    void lateDate_refundsDifference_cancelRestores_cashUntouched_idempotent() throws Exception {
        Sg sg = enroll(group(TOQ));
        accrueOn(sg, "05.12.2026");
        pay(sg, FEE, "05.12.2026");
        accrueOn(sg, "05.01.2027");
        BillingPeriod jan = period(sg, "05.01.2027");
        assertThat(jan.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        assertThat(sg(sg).getBalance()).isEqualByComparingTo("-780000");

        long cashTx = count("cash_transactions");
        long paymentsBefore = count("payments");

        clock.setDate(d("10.01.2027"));
        JsonNode pv = preview(sg, "?date=2027-01-15");
        assertThat(pv.get("lastPeriod").get("written").asBoolean()).isTrue();
        assertThat(pv.get("lastPeriod").get("action").asText()).isEqualTo("REFUND");
        money(pv.get("lastPeriod").get("diff"), 325_000 - FEE);
        money(pv.get("balanceAfter"), -325_000);

        JsonNode r = set(sg, "{\"date\":\"2027-01-15\"}");
        assertThat(r.get("recalculated")).hasSize(1);
        BillingPeriod refunded = period(sg, "05.01.2027");
        assertThat(refunded.getAmount()).isEqualByComparingTo("325000");
        assertThat(refunded.getProratedLessons()).isEqualTo(5);
        List<BalanceTransaction> ledger = ledgerOf(jan.getId());
        assertThat(ledger).hasSize(2);
        BalanceTransaction refund = ledger.get(1);
        assertThat(refund.getType()).isEqualTo(BalanceTransactionType.PERIOD_REFUND);
        assertThat(refund.getAmount()).isEqualByComparingTo("455000");
        assertThat(refund.getRelatedTxId()).isEqualTo(jan.getChargeTxId());
        assertThat(refund.getEffectiveDate()).isEqualTo(d("05.01.2027"));
        assertThat(sg(sg).getBalance()).isEqualByComparingTo("-325000");

        // Idempotent: xuddi shu sana qayta — yangi ledger yozuvi yo'q
        set(sg, "{\"date\":\"2027-01-15\"}");
        assertThat(ledgerOf(jan.getId())).hasSize(2);

        // Bekor qilish — davr qayta tiklanadi
        JsonNode cancelPv = preview(sg, "");
        assertThat(cancelPv.get("recalculated")).hasSize(1);
        money(cancelPv.get("recalculated").get(0).get("diff"), FEE - 325_000);
        set(sg, "{\"date\":null}");
        BillingPeriod restored = period(sg, "05.01.2027");
        assertThat(restored.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(FEE));
        assertThat(restored.getProratedLessons()).isNull();
        List<BalanceTransaction> l3 = ledgerOf(jan.getId());
        assertThat(l3).hasSize(3);
        assertThat(l3.get(2).getType()).isEqualTo(BalanceTransactionType.PERIOD_CHARGE);
        assertThat(l3.get(2).getAmount()).isEqualByComparingTo("-455000");
        StudentGroup s = sg(sg);
        assertThat(s.getPlannedEndDate()).isNull();
        assertThat(s.getBalance()).isEqualByComparingTo("-780000");
        // Bekor qilingan sana bilan job yopmaydi
        job("15.01.2027");
        assertThat(sg(sg).getIsActive()).isTrue();

        // Kassa va to'lovlarga tegilmadi
        assertThat(count("cash_transactions")).isEqualTo(cashTx);
        assertThat(count("payments")).isEqualTo(paymentsBefore);
    }

    // ── Sana bugun / o'tgan — shu so'rovda yopiladi ─────────────────────

    @Test
    void dateToday_closesImmediately_withRefund() throws Exception {
        Sg sg = enroll(group(TOQ));
        accrueOn(sg, "05.12.2026");
        accrueOn(sg, "05.01.2027");
        clock.setDate(d("15.01.2027"));

        JsonNode pv = preview(sg, "?date=2027-01-15");
        assertThat(pv.get("closesNow").asBoolean()).isTrue();
        JsonNode r = set(sg, "{\"date\":\"2027-01-15\",\"comment\":\"Oilaviy sabab\"}");
        assertThat(r.get("closed").asBoolean()).isTrue();
        assertThat(r.get("closedOn").asText()).isEqualTo("2027-01-15");
        StudentGroup s = sg(sg);
        assertThat(s.getIsActive()).isFalse();
        assertThat(s.getLeaveDate()).isEqualTo(d("15.01.2027"));
        assertThat(s.getExitReasonCode()).isEqualTo(ExitReasonCode.GRADUATED);
        assertThat(s.getExitNotes()).isEqualTo("Oilaviy sabab");
        assertThat(period(sg, "05.01.2027").getAmount()).isEqualByComparingTo("325000");
        assertThat(s.getBalance()).isEqualByComparingTo("-1105000");   // 780 000 + 325 000 qarz qoladi

        // Yopilgan yozilmada qayta o'zgartirish — 409
        patchAs(sg, "{\"date\":null}", "ADMIN").andExpect(status().isConflict());
    }

    // ── Validatsiya ─────────────────────────────────────────────────────

    @Test
    void validation_rangesAndStates() throws Exception {
        Long g = group(TOQ);
        Sg sg = enroll(g);
        accrueOn(sg, "05.12.2026");
        accrueOn(sg, "05.01.2027");
        clock.setDate(d("10.01.2027"));

        // joriy davr boshidan (05.01) oldin
        patchAs(sg, "{\"date\":\"2027-01-04\"}", "ADMIN").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("plannedEnd.beforeCurrentPeriod"))
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("05.01.2027")));
        // guruh tugash sanasidan keyin
        inTx(() -> {
            Group gr = groupRepo.findById(g).orElseThrow();
            gr.setEndDate(d("20.01.2027"));
            groupRepo.save(gr);
        });
        patchAs(sg, "{\"date\":\"2027-01-25\"}", "ADMIN").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("plannedEnd.afterGroupEnd"));
        // boshqa o'quvchining yozilmasi — 404
        Sg other = enroll(g);
        mvc.perform(patch("/api/students/" + other.student() + "/groups/" + sg.id() + "/planned-end")
                .with(user("test-admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"2027-01-15\"}"))
            .andExpect(status().isNotFound());
        // muzlatilgan — 409
        inTx(() -> {
            StudentGroup s = sgRepo.findById(other.id()).orElseThrow();
            s.setIsActive(false);
            s.setFrozenFrom(d("01.01.2027"));
            s.setExitReason("FROZEN");
            sgRepo.save(s);
        });
        patchAs(other, "{\"date\":\"2027-01-15\"}", "ADMIN").andExpect(status().isConflict());

        // PER_LESSON — davr yo'q, faqat yopiladi
        Long student = fixtures.student();
        Long perLessonId = fixtures.enrollment(student, g).start(d("05.12.2026")).perLesson(60_000).save();
        Sg perLesson = new Sg(student, g, perLessonId);
        JsonNode pv = preview(perLesson, "?date=2027-01-15");
        assertThat(pv.path("lastPeriod").isMissingNode() || pv.path("lastPeriod").isNull()).isTrue();
        assertThat(dates(pv.get("warnings"))).contains("PER_LESSON");
        patchAs(perLesson, "{\"date\":\"2027-01-15\",\"manualAmount\":1000,\"comment\":\"x\"}", "ADMIN")
            .andExpect(status().isBadRequest());
        set(perLesson, "{\"date\":\"2027-01-15\"}");
        job("15.01.2027");
        assertThat(sg(perLesson).getIsActive()).isFalse();
    }

    // ── Guruh end_date: shu qoida (individual dars narxi bilan) va tugatish sanasi bilan kichigi ─

    @Test
    void groupEndDate_sameRule_andMinWithPlannedEnd() throws Exception {
        Long g = group(TOQ);
        Sg withPrice = enroll(g, 60_000L, "0");
        Sg planned = enroll(g);
        accrueOn(withPrice, "05.12.2026");
        accrueOn(planned, "05.12.2026");
        clock.setDate(d("20.12.2026"));
        set(planned, "{\"date\":\"2027-01-13\"}");

        // Ta'sir preview'i tugatish sanasini ko'rsatadi
        GroupEndDateDtos.Impact impact = endDates.impact(g, d("15.01.2027"));
        GroupEndDateDtos.ImpactRow row = impact.enrollments().stream()
            .filter(x -> x.studentGroupId().equals(planned.id())).findFirst().orElseThrow();
        assertThat(row.plannedEndDate()).isEqualTo(d("13.01.2027"));
        assertThat(row.effectiveEndDate()).isEqualTo(d("13.01.2027"));

        fixtures.loginAs(UserRole.SUPER_ADMIN);
        GroupRequest req = inTx(() -> {
            Group gr = groupRepo.findById(g).orElseThrow();
            GroupRequest r = new GroupRequest();
            r.setGroupName(gr.getGroupName());
            r.setCourseId(gr.getCourse().getId());
            r.setStartDate(gr.getStartDate());
            r.setEndDate(d("15.01.2027"));
            r.setMaxStudents(gr.getMaxStudents());
            return r;
        });
        groups.updateGroup(g, req);

        job("05.01.2027");
        // guruh tugashi 15.01: 5 dars × 60 000 (individual dars narxi)
        BillingPeriod a = period(withPrice, "05.01.2027");
        assertThat(a.getAmount()).isEqualByComparingTo("300000");
        assertThat(a.getProratedLessons()).isEqualTo(5);
        // tugatish 13.01 < guruh 15.01: 06, 08, 11, 13 → 4 × 65 000
        BillingPeriod b = period(planned, "05.01.2027");
        assertThat(b.getAmount()).isEqualByComparingTo("260000");
        assertThat(b.getProratedLessons()).isEqualTo(4);

        job("13.01.2027");
        assertThat(sg(planned).getIsActive()).isFalse();
        assertThat(sg(withPrice).getIsActive()).isTrue();   // guruh tugashida avtomatik yopilmaydi (avvalgi qoida)
        job("05.02.2027");
        assertThat(periods(withPrice)).hasSize(2);
    }

    // ── Audit ────────────────────────────────────────────────────────────

    @Test
    void audit_changesAndLabel() throws Exception {
        Sg sg = enroll(group(TOQ));
        accrueOn(sg, "05.12.2026");
        accrueOn(sg, "05.01.2027");
        clock.setDate(d("10.01.2027"));
        set(sg, "{\"date\":\"2027-01-15\",\"comment\":\"Ota-onasi so'radi\"}");

        String fullName = inTx(() -> {
            var s = studentRepo.findById(sg.student()).orElseThrow();
            return s.getFirstName() + " " + s.getLastName();
        });
        String groupName = inTx(() -> groupRepo.findById(sg.group()).orElseThrow().getGroupName());

        Map<String, Object> row = null;
        long deadline = System.currentTimeMillis() + 5000;
        while (row == null && System.currentTimeMillis() < deadline) {
            List<Map<String, Object>> rows = jdbc.query("SELECT entity_id, entity_label, summary, details_json "
                    + "FROM audit_logs WHERE action = 'UPDATE' AND entity_type = 'StudentGroup' ORDER BY id DESC",
                (rs, i) -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("entity_id", rs.getLong("entity_id"));
                    m.put("entity_label", rs.getString("entity_label"));
                    m.put("summary", rs.getString("summary"));
                    m.put("details_json", rs.getString("details_json"));
                    return m;
                });
            row = rows.isEmpty() ? null : rows.get(0);
            if (row == null) {
                Thread.sleep(50);
            }
        }
        assertThat(row).as("audit yozuvi").isNotNull();
        assertThat(((Number) row.get("entity_id")).longValue()).isEqualTo(sg.student());
        assertThat(row.get("entity_label")).isEqualTo(fullName + " — " + groupName);
        assertThat((String) row.get("summary")).startsWith("O'qishni tugatish sanasi 15.01.2027")
            .contains("780 000 → 325 000");
        Map<String, JsonNode> changes = new HashMap<>();
        objectMapper.readTree((String) row.get("details_json")).get("changes")
            .forEach(c -> changes.put(c.get("field").asText(), c));
        assertThat(changes).containsKeys("plannedEndDate", "comment", "lastPeriod", "lastPeriodAmount", "lessons",
            "lessonPrice", "refundAmount", "group", "studentGroupId");
        assertThat(changes.get("plannedEndDate").get("new").asText()).isEqualTo("2027-01-15");
        money(changes.get("lastPeriodAmount").get("old"), FEE);
        money(changes.get("lastPeriodAmount").get("new"), 325_000);
        money(changes.get("refundAmount").get("new"), 455_000);
    }
}
