package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.FreezeDateChangeRequest;
import com.crm.dto.request.FreezeStudentRequest;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.request.TransferCarryRepairRequest;
import com.crm.dto.request.TransferGroupRequest;
import com.crm.dto.response.BalanceHistoryItemDto;
import com.crm.dto.response.FreezeDateDtos;
import com.crm.dto.response.FreezeStudentResponse;
import com.crm.dto.response.TransferCarryDtos.Report;
import com.crm.dto.response.TransferCarryDtos.Row;
import com.crm.entity.Attendance;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.Group;
import com.crm.entity.GroupScheduleDay;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.AttendanceStatus;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.repository.AttendanceRepository;
import com.crm.repository.BalanceTransactionRepository;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.GroupRepository;
import com.crm.repository.GroupScheduleDayRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.crm.service.BalanceTransactionService;
import com.crm.service.PaymentService;
import com.crm.service.StudentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V100 — ko'chirishda joriy davr yangi SG ga "ko'chirilgan davr" bo'lib o'tadi (charge_tx_id yo'q, carried_tx_id =
 * TRANSFER_IN); muzlatish / chiqish / planned-end / langar uni ko'radi. O'tgan sana bilan muzlatish (frozenFrom),
 * muzlatish sanasini o'zgartirish va eski (V100 dan oldingi) yozilmalar ta'miri.
 *
 * <pre>
 * Prod holatlari (docs/ops/frozen-overdue-sg551-sg483.sql):
 *  SG 551 — 700 000, davr 05.12–04.01, ko'chirish 10.12 va 11.12, muzlatish 12.12 → 700 000 × 24/31 = 541 935
 *  SG 483 — 400 000, davr 15.11–14.12, ko'chirish 25.11, muzlatish 01.12 → 400 000 × 14/30 = 186 667
 * </pre>
 */
class TransferCarryTest extends AbstractBillingIT {

    private static final List<String> TOQ = List.of("MONDAY", "WEDNESDAY", "FRIDAY");

    @Autowired StudentService students;
    @Autowired PaymentService payments;
    @Autowired BalanceTransactionService balances;
    @Autowired AccrualService accrual;
    @Autowired EnrollmentLifecycleService lifecycle;
    @Autowired TransferCarryRepairService repair;
    @Autowired LessonChargeService lessons;
    @Autowired StudentGroupRepository sgRepo;
    @Autowired StudentRepository studentRepo;
    @Autowired GroupRepository groupRepo;
    @Autowired GroupScheduleDayRepository scheduleRepo;
    @Autowired BalanceTransactionRepository txRepo;
    @Autowired BillingPeriodRepository periodRepo;
    @Autowired AttendanceRepository attendanceRepo;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    record Ids(Long student, Long group, Long sg) {
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private Ids enroll(long fee, String start) {
        Long student = fixtures.student();
        Long group = fixtures.group(fixtures.course(fee));
        Long sg = fixtures.enrollment(student, group).start(d(start)).save();
        return new Ids(student, group, sg);
    }

    private Long scheduledGroup(long fee) {
        Long id = fixtures.group(fixtures.course(fee));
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

    /** {@code from} → yangi guruh ({@code fee}), {@code date} kuni. */
    private Ids transfer(Ids from, long fee, String date) {
        return transferTo(from, fixtures.group(fixtures.course(fee)), date);
    }

    private Ids transferTo(Ids from, Long toGroup, String date) {
        clock.setDate(d(date));
        fixtures.loginAs(UserRole.ADMIN);
        TransferGroupRequest r = new TransferGroupRequest();
        r.setFromGroupId(from.group());
        r.setToGroupId(toGroup);
        students.transferGroup(from.student(), r);
        Long sg = inTx(() -> sgRepo.findByStudentIdAndGroupIdAndIsActiveTrue(from.student(), toGroup).orElseThrow().getId());
        return new Ids(from.student(), toGroup, sg);
    }

    private FreezeStudentResponse freeze(Ids ids, String date) {
        clock.setDate(d(date));
        fixtures.loginAs(UserRole.ADMIN);
        FreezeStudentRequest r = new FreezeStudentRequest();
        r.setGroupId(ids.group());
        return students.freezeStudent(ids.student(), r);
    }

    private FreezeStudentRequest backdated(Ids ids, String frozenFrom, String note) {
        FreezeStudentRequest r = new FreezeStudentRequest();
        r.setGroupId(ids.group());
        r.setFrozenFrom(frozenFrom != null ? d(frozenFrom) : null);
        r.setNote(note);
        return r;
    }

    private FreezeDateChangeRequest dateChange(Ids ids, String date, String note) {
        FreezeDateChangeRequest r = new FreezeDateChangeRequest();
        r.setStudentGroupId(ids.sg());
        r.setFrozenFrom(date != null ? d(date) : null);
        r.setNote(note);
        return r;
    }

    /** V100 dan oldingi holat: ko'chirilgan davr qatori yo'q. */
    private void dropCarried(Ids ids) {
        jdbc.update("DELETE FROM billing_periods WHERE carried_from_period_id IS NOT NULL AND student_group_id = ?",
            ids.sg());
    }

    private Report dryRun(Ids... targets) {
        return run(true, targets);
    }

    private Report apply(Ids... targets) {
        return run(false, targets);
    }

    private Report run(boolean dryRun, Ids... targets) {
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        TransferCarryRepairRequest r = new TransferCarryRepairRequest();
        r.setStudentGroupIds(java.util.Arrays.stream(targets).map(Ids::sg).toList());
        return repair.repair(r, dryRun);
    }

    private static Row row(Report report, Ids ids) {
        return report.rows().stream().filter(r -> r.studentGroupId().equals(ids.sg())).findFirst().orElseThrow();
    }

    private StudentGroup sg(Long id) {
        return inTx(() -> sgRepo.findById(id).orElseThrow());
    }

    private BigDecimal balance(Ids ids) {
        return sg(ids.sg()).getBalance();
    }

    private BigDecimal ledgerSum(Ids ids) {
        return ledger(ids).stream().map(BalanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<BalanceTransaction> ledger(Ids ids) {
        return inTx(() -> txRepo.findByStudentGroup_IdOrderByIdAsc(ids.sg()));
    }

    private List<BalanceTransaction> ledger(Ids ids, BalanceTransactionType type) {
        return ledger(ids).stream().filter(t -> t.getType() == type).toList();
    }

    private List<BillingPeriod> periods(Ids ids) {
        return inTx(() -> periodRepo.findByStudentGroupIdOrderByPeriodStartAsc(ids.sg()));
    }

    private BillingPeriod carried(Ids ids) {
        return periods(ids).stream().filter(BillingPeriod::carried).findFirst().orElseThrow();
    }

    private long count(String table) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return n != null ? n : 0L;
    }

    private void attend(Ids ids, String date) {
        inTx(() -> {
            Attendance a = attendanceRepo.save(Attendance.builder()
                .student(studentRepo.findById(ids.student()).orElseThrow())
                .group(groupRepo.findById(ids.group()).orElseThrow())
                .attendanceDate(d(date))
                .status(AttendanceStatus.PRESENT)
                .build());
            lessons.sync(a);
        });
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run)
            .isInstanceOf(CodedException.class)
            .extracting(e -> ((CodedException) e).getCode())
            .isEqualTo(code);
    }

    /** SG 551 shakli: 700 000, 05.12 dan; A → B (10.12) → C (11.12). */
    private Ids[] chain551(Long paid) {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        if (paid != null) {
            pay(a, paid, "06.12.2026");
        }
        Ids b = transfer(a, 700_000, "10.12.2026");
        Ids c = transfer(b, 700_000, "11.12.2026");
        return new Ids[]{a, b, c};
    }

    // ── 1) transfer → muzlatish ─────────────────────────────────────────

    @Test
    void transferTwice_thenFreeze_refundsCarriedPeriod_sg551() {
        Ids[] chain = chain551(null);
        Ids a = chain[0];
        Ids b = chain[1];
        Ids c = chain[2];

        BillingPeriod source = periods(a).get(0);
        BillingPeriod inB = carried(b);
        BillingPeriod inC = carried(c);
        // ko'chirilgan davr: o'sha chegaralar va summa, charge yo'q, TRANSFER_IN bog'langan
        assertThat(inB.getCarriedFromPeriodId()).isEqualTo(source.getId());
        assertThat(inC.getCarriedFromPeriodId()).isEqualTo(inB.getId());
        assertThat(inC.getPeriodStart()).isEqualTo(d("05.12.2026"));
        assertThat(inC.getPeriodEnd()).isEqualTo(d("04.01.2027"));
        assertThat(inC.getAmount()).isEqualByComparingTo("700000");
        assertThat(inC.getStatus()).isEqualTo(BillingPeriodStatus.CHARGED);
        assertThat(inC.getChargeTxId()).isNull();
        BalanceTransaction inTx = ledger(c, BalanceTransactionType.TRANSFER_IN).get(0);
        assertThat(inC.getCarriedTxId()).isEqualTo(inTx.getId());
        assertThat(inTx.getAmount()).isEqualByComparingTo("-700000");
        // ledger o'zgarmadi — ikki marta hisoblanmagan, langar davomi
        assertThat(balance(c)).isEqualByComparingTo("-700000");
        assertThat(ledger(c)).extracting(BalanceTransaction::getType).containsExactly(BalanceTransactionType.TRANSFER_IN);
        assertThat(sg(c.sg()).getPaymentStartDate()).isEqualTo(d("05.01.2027"));
        accrual.accrueUpTo(c.sg(), d("11.12.2026"));
        assertThat(periods(c)).hasSize(1);

        FreezeStudentResponse res = freeze(c, "12.12.2026");

        assertThat(res.getRefundLines()).singleElement().satisfies(l -> {
            assertThat(l.getAmount()).isEqualByComparingTo("541935");
            assertThat(l.getEffectiveDate()).isEqualTo(d("12.12.2026"));
        });
        BillingPeriod after = carried(c);
        assertThat(after.getStatus()).isEqualTo(BillingPeriodStatus.PARTIALLY_REFUNDED);
        assertThat(after.getRefundedAmount()).isEqualByComparingTo("541935");
        BalanceTransaction refund = ledger(c, BalanceTransactionType.PERIOD_REFUND).get(0);
        assertThat(refund.getBillingPeriodId()).isEqualTo(after.getId());
        assertThat(refund.getRelatedTxId()).isEqualTo(inTx.getId());
        assertThat(balance(c)).isEqualByComparingTo("-158065");
        // manba yozilmalar tegilmagan
        assertThat(periods(a).get(0).getStatus()).isEqualTo(BillingPeriodStatus.CHARGED);
        assertThat(balance(a)).isEqualByComparingTo("0");
        assertThat(balance(b)).isEqualByComparingTo("0");
        // ta'mir uchun nomzod emas
        assertThat(row(dryRun(c), c).reasonCode()).isEqualTo("REPAIRED");
    }

    @Test
    void transfer_partiallyPaid_thenFreeze_refundsFromCarried() {
        Ids[] chain = chain551(300_000L);
        Ids c = chain[2];
        assertThat(balance(c)).isEqualByComparingTo("-400000");
        BalanceTransaction in = ledger(c, BalanceTransactionType.TRANSFER_IN).get(0);
        assertThat(in.getAmount()).isEqualByComparingTo("-400000");

        freeze(c, "12.12.2026");

        BalanceTransaction refund = ledger(c, BalanceTransactionType.PERIOD_REFUND).get(0);
        assertThat(refund.getAmount()).isEqualByComparingTo("541935");
        assertThat(refund.getRelatedTxId()).isEqualTo(in.getId());
        assertThat(balance(c)).isEqualByComparingTo("141935");
    }

    /** Balans tarixi: ko'chirilgan davr belgisi va zanjirdagi eng birinchi manba guruhi (SG 551: A → B → C). */
    @Test
    void balanceHistory_carriedPeriodRef_pointsToFirstSourceGroup_sg551() {
        Ids[] chain = chain551(null);
        Ids a = chain[0];
        Ids b = chain[1];
        Ids c = chain[2];
        freeze(c, "12.12.2026");
        String groupA = inTx(() -> groupRepo.findById(a.group()).orElseThrow().getGroupName());
        assertThat(groupA).isNotBlank();

        List<BalanceHistoryItemDto> historyC = inTx(() -> balances.getHistory(c.student(), c.group(), null, null));
        BalanceHistoryItemDto refund = historyC.stream()
            .filter(i -> i.getType() == BalanceTransactionType.PERIOD_REFUND).findFirst().orElseThrow();
        assertThat(refund.getBillingPeriod()).isNotNull();
        assertThat(refund.getBillingPeriod().carried()).isTrue();
        // C ning davri B dan, B niki A dan — manba A (ikki marta ko'chirilgan)
        assertThat(refund.getBillingPeriod().carriedFromGroupName()).isEqualTo(groupA);

        // A ning o'z davri — oddiy
        BalanceHistoryItemDto charge = inTx(() -> balances.getHistory(a.student(), a.group(), null, null)).stream()
            .filter(i -> i.getType() == BalanceTransactionType.PERIOD_CHARGE).findFirst().orElseThrow();
        assertThat(charge.getBillingPeriod().carried()).isFalse();
        assertThat(charge.getBillingPeriod().carriedFromGroupName()).isNull();

        // Manba davr o'chirilgan (FK yo'q, rollback) — topilgan eng chuqur manba: B
        String groupB = inTx(() -> groupRepo.findById(b.group()).orElseThrow().getGroupName());
        jdbc.update("DELETE FROM billing_periods WHERE id = ?", periods(a).get(0).getId());
        BalanceHistoryItemDto refundAfter = inTx(() -> balances.getHistory(c.student(), c.group(), null, null))
            .stream().filter(i -> i.getType() == BalanceTransactionType.PERIOD_REFUND).findFirst().orElseThrow();
        assertThat(refundAfter.getBillingPeriod().carried()).isTrue();
        assertThat(refundAfter.getBillingPeriod().carriedFromGroupName()).isEqualTo(groupB);
    }

    @Test
    void transfer_fullyPaid_thenFreeze_refundNotLinkedToPositiveCredit() {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        pay(a, 700_000, "06.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");

        BillingPeriod carried = carried(b);
        assertThat(carried.getCarriedTxId()).isNull();
        assertThat(balance(b)).isEqualByComparingTo("0");

        freeze(b, "12.12.2026");

        BalanceTransaction refund = ledger(b, BalanceTransactionType.PERIOD_REFUND).get(0);
        assertThat(refund.getAmount()).isEqualByComparingTo("541935");
        assertThat(refund.getRelatedTxId()).isNull();
        assertThat(balance(b)).isEqualByComparingTo("541935");
    }

    @Test
    void sourcePartiallyRefunded_carriedKeepsRefundedPart() {
        // manba davr 300 000 ga qisman qaytarilgan (planned-end va h.k.) — ko'chirilgan qator shuni oladi
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        inTx(() -> {
            BillingPeriod p = periodRepo.findByStudentGroupIdOrderByPeriodStartAsc(a.sg()).get(0);
            p.setRefundedAmount(BigDecimal.valueOf(500_000));
            p.setStatus(BillingPeriodStatus.PARTIALLY_REFUNDED);
            periodRepo.save(p);
        });
        Ids b = transfer(a, 700_000, "10.12.2026");
        BillingPeriod carried = carried(b);
        assertThat(carried.getStatus()).isEqualTo(BillingPeriodStatus.PARTIALLY_REFUNDED);
        assertThat(carried.getRefundedAmount()).isEqualByComparingTo("500000");

        freeze(b, "12.12.2026");
        // 541 935 kerak edi, lekin qaytarilmagan qism 200 000 — ortig'i qaytarilmaydi
        assertThat(ledger(b, BalanceTransactionType.PERIOD_REFUND)).singleElement()
            .satisfies(t -> assertThat(t.getAmount()).isEqualByComparingTo("200000"));
        assertThat(carried(b).getStatus()).isEqualTo(BillingPeriodStatus.REFUNDED);
    }

    // ── 2) transfer → chiqish / langar / planned-end ────────────────────

    @Test
    void transfer_thenLeave_noRefund_carriedStaysCharged() {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");

        clock.setDate(d("12.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        inTx(() -> lifecycle.leave(b.student(), b.group(), "LEFT", "Ketdi"));

        assertThat(ledger(b)).extracting(BalanceTransaction::getType)
            .containsExactly(BalanceTransactionType.TRANSFER_IN);
        assertThat(balance(b)).isEqualByComparingTo("-700000");
        assertThat(carried(b).getStatus()).isEqualTo(BillingPeriodStatus.CHARGED);
        accrual.accrueUpTo(b.sg(), d("05.01.2027"));
        assertThat(periods(b)).hasSize(1);
    }

    @Test
    void transfer_thenReanchorIntoCarriedPeriod_isOverlap() {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");

        clock.setDate(d("12.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        // ilgari davr yo'q edi → langar 20.12 ga surilib, 05.12–04.01 ikkinchi marta hisoblanardi
        assertCode(() -> students.updatePaymentStartDate(b.student(), b.group(), d("20.12.2026"), null),
            "billing.anchor.overlap");
        assertThat(sg(b.sg()).getPaymentStartDate()).isEqualTo(d("05.01.2027"));
        assertThat(balance(b)).isEqualByComparingTo("-700000");
    }

    @Test
    void transfer_thenPlannedEnd_manualAmount_refundsCarried() throws Exception {
        Long groupA = scheduledGroup(780_000);
        Long student = fixtures.student();
        Ids a = new Ids(student, groupA, fixtures.enrollment(student, groupA).start(d("05.12.2026")).save());
        accrueOn(a, "05.12.2026");
        Ids b = transferTo(a, scheduledGroup(780_000), "10.12.2026");
        BillingPeriod carried = carried(b);

        clock.setDate(d("12.12.2026"));
        String url = "/api/students/" + b.student() + "/groups/" + b.sg() + "/planned-end";
        String body = mvc.perform(get(url + "/preview?date=2026-12-20&manualAmount=300000")
                .with(user("test-admin").roles("ADMIN")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode last = objectMapper.readTree(body).get("data").get("lastPeriod");
        assertThat(last.get("written").asBoolean()).isTrue();
        assertThat(last.get("action").asText()).isEqualTo("REFUND");

        mvc.perform(patch(url).with(user("test-admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"2026-12-20\",\"manualAmount\":300000,\"comment\":\"Kelishuv\"}"))
            .andExpect(status().isOk());

        BillingPeriod after = carried(b);
        assertThat(after.getAmount()).isEqualByComparingTo("300000");
        assertThat(after.getChargeTxId()).isNull();
        BalanceTransaction refund = ledger(b, BalanceTransactionType.PERIOD_REFUND).get(0);
        assertThat(refund.getAmount()).isEqualByComparingTo("480000");
        assertThat(refund.getBillingPeriodId()).isEqualTo(carried.getId());
        assertThat(refund.getRelatedTxId()).isEqualTo(carried.getCarriedTxId());
        assertThat(balance(b)).isEqualByComparingTo("-300000");
    }

    // ── 3) o'tgan sana bilan muzlatish ──────────────────────────────────

    @Test
    void freeze_backdatedFrozenFrom_refundsFromThatDate() {
        Ids ids = enroll(700_000, "05.12.2026");
        accrueOn(ids, "05.12.2026");
        clock.setDate(d("20.12.2026"));

        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "12.12.2026", " ")),
            "freeze.frozenFrom.noteRequired");
        fixtures.loginAs(UserRole.ACCOUNTANT);
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "12.12.2026", "Kasal")),
            "freeze.frozenFrom.forbidden");
        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "04.12.2026", "Kasal")),
            "freeze.date.beforeJoin");
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "21.12.2026", "Kasal")),
            "freeze.date.future");
        FreezeStudentRequest conflict = backdated(ids, "12.12.2026", "Kasal");
        conflict.setFreezeDate(d("13.12.2026"));
        assertCode(() -> students.freezeStudent(ids.student(), conflict), "freeze.date.conflict");
        assertThat(sg(ids.sg()).getFrozenFrom()).isNull();

        FreezeStudentResponse preview = students.previewFreeze(ids.student(), backdated(ids, "12.12.2026", "Kasal"));
        FreezeStudentResponse res = students.freezeStudent(ids.student(), backdated(ids, "12.12.2026", "Kasal"));

        assertThat(res.getRefundLines()).singleElement().satisfies(l -> {
            assertThat(l.getAmount()).isEqualByComparingTo("541935");
            assertThat(l.getEffectiveDate()).isEqualTo(d("12.12.2026"));
        });
        assertThat(preview.getBalanceAfter()).isEqualByComparingTo(res.getBalanceAfter());
        StudentGroup after = sg(ids.sg());
        assertThat(after.getFrozenFrom()).isEqualTo(d("12.12.2026"));
        assertThat(after.getBalance()).isEqualByComparingTo("-158065");
    }

    @Test
    void freeze_backdated_limits_tooOld_andAttendance() {
        Ids ids = enroll(700_000, "15.11.2026");
        accrueOn(ids, "15.11.2026");
        clock.setDate(d("20.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        // 32 kun oldin — taqiq; 31 kun — ruxsat (oddiy freezeDate 30 kun)
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "18.11.2026", "Kasal")),
            "freeze.date.tooOld");
        attend(ids, "25.11.2026");
        assertCode(() -> students.freezeStudent(ids.student(), backdated(ids, "24.11.2026", "Kasal")),
            "freeze.date.beforeAttendance");

        Ids other = enroll(700_000, "15.11.2026");
        accrueOn(other, "15.11.2026");
        clock.setDate(d("20.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        FreezeStudentRequest legacy = new FreezeStudentRequest();
        legacy.setGroupId(other.group());
        legacy.setFreezeDate(d("19.11.2026"));
        assertCode(() -> students.freezeStudent(other.student(), legacy), "freeze.date.tooOld");
        students.freezeStudent(other.student(), backdated(other, "19.11.2026", "Kasal edi"));
        assertThat(sg(other.sg()).getFrozenFrom()).isEqualTo(d("19.11.2026"));
    }

    // ── 4) muzlatish sanasini o'zgartirish ──────────────────────────────

    @Test
    void changeFreezeDate_recomputesRefund_previewEqualsApply() {
        Ids ids = enroll(700_000, "05.12.2026");
        accrueOn(ids, "05.12.2026");
        freeze(ids, "12.12.2026");
        assertThat(balance(ids)).isEqualByComparingTo("-158065");
        long cash = count("cash_transactions");
        long paid = count("payments");

        clock.setDate(d("14.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, "12.12.2026", "x")),
            "freeze.dateChange.same");
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, null, "x")),
            "freeze.dateChange.dateRequired");
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, "06.12.2026", null)),
            "freeze.frozenFrom.noteRequired");
        fixtures.loginAs(UserRole.ACCOUNTANT);
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, "06.12.2026", "x")),
            "freeze.frozenFrom.forbidden");
        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, "04.12.2026", "x")),
            "freeze.date.beforeJoin");

        // erta sana: 30 kun → 677 419
        FreezeDateDtos.Result pv = students.previewFreezeDateChange(ids.student(), dateChange(ids, "06.12.2026", "x"));
        assertThat(pv.applied()).isFalse();
        assertThat(pv.oldRefundTotal()).isEqualByComparingTo("541935");
        assertThat(pv.newRefundTotal()).isEqualByComparingTo("677419");
        assertThat(pv.refundDiff()).isEqualByComparingTo("135484");
        assertThat(sg(ids.sg()).getFrozenFrom()).isEqualTo(d("12.12.2026"));

        FreezeDateDtos.Result res = students.changeFreezeDate(ids.student(),
            dateChange(ids, "06.12.2026", "Aslida 06.12 dan kelmagan"));
        assertThat(res.applied()).isTrue();
        assertThat(res.balanceAfter()).isEqualByComparingTo(pv.balanceAfter());
        assertThat(res.newRefundTotal()).isEqualByComparingTo(pv.newRefundTotal());
        assertThat(balance(ids)).isEqualByComparingTo("-22581");
        StudentGroup s = sg(ids.sg());
        assertThat(s.getFrozenFrom()).isEqualTo(d("06.12.2026"));
        BillingPeriod p = periods(ids).get(0);
        assertThat(p.getRefundedAmount()).isEqualByComparingTo("677419");
        assertThat(p.getStatus()).isEqualTo(BillingPeriodStatus.PARTIALLY_REFUNDED);
        // eski qaytarim REVERSAL bilan bekor, yangisi yangi sanada
        assertThat(ledger(ids, BalanceTransactionType.REVERSAL)).singleElement()
            .satisfies(t -> assertThat(t.getAmount()).isEqualByComparingTo("-541935"));
        BalanceTransaction last = ledger(ids, BalanceTransactionType.PERIOD_REFUND).get(1);
        assertThat(last.getAmount()).isEqualByComparingTo("677419");
        assertThat(last.getEffectiveDate()).isEqualTo(d("06.12.2026"));
        assertThat(last.getRelatedTxId()).isEqualTo(p.getChargeTxId());

        // kech sana (hisoblangan davr ichida): 26 kun → 587 097
        students.changeFreezeDate(ids.student(), dateChange(ids, "10.12.2026", "Tuzatish"));
        assertThat(periods(ids).get(0).getRefundedAmount()).isEqualByComparingTo("587097");
        assertThat(balance(ids)).isEqualByComparingTo("-112903");
        assertThat(ledgerSum(ids)).isEqualByComparingTo(balance(ids));
        assertThat(count("cash_transactions")).isEqualTo(cash);
        assertThat(count("payments")).isEqualTo(paid);

        // muzlatilmagan yozilma
        Ids active = enroll(700_000, "05.12.2026");
        assertCode(() -> students.changeFreezeDate(active.student(), dateChange(active, "06.12.2026", "x")),
            "freeze.dateChange.notFrozen");
    }

    @Test
    void changeFreezeDate_later_intoUnbilledDays_isRejected() {
        Ids ids = enroll(700_000, "05.11.2026");
        accrueOn(ids, "05.11.2026");
        freeze(ids, "01.12.2026");
        assertThat(periods(ids)).hasSize(1);

        clock.setDate(d("10.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        // 05.12–07.12 hech qaysi davrda yo'q — muzlatilgan yozilma hisoblanmagan
        assertCode(() -> students.changeFreezeDate(ids.student(), dateChange(ids, "08.12.2026", "x")),
            "freeze.dateChange.unbilled");
        // davr ichida kechroq — ruxsat: 03.12 → 2 kun (03.12–04.12) = 46 667
        students.changeFreezeDate(ids.student(), dateChange(ids, "03.12.2026", "x"));
        assertThat(periods(ids).get(0).getRefundedAmount()).isEqualByComparingTo("46667");
    }

    @Test
    void changeFreezeDate_onCarriedPeriod() {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");
        freeze(b, "12.12.2026");
        assertThat(carried(b).getRefundedAmount()).isEqualByComparingTo("541935");

        clock.setDate(d("14.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> students.changeFreezeDate(b.student(), dateChange(b, "09.12.2026", "x")),
            "freeze.date.beforeJoin");
        FreezeDateDtos.Result res = students.changeFreezeDate(b.student(), dateChange(b, "10.12.2026", "x"));
        assertThat(res.periods()).singleElement().satisfies(l -> {
            assertThat(l.carried()).isTrue();
            assertThat(l.newRefund()).isEqualByComparingTo("587097");
        });
        BillingPeriod carried = carried(b);
        assertThat(carried.getRefundedAmount()).isEqualByComparingTo("587097");
        assertThat(ledger(b, BalanceTransactionType.PERIOD_REFUND).get(1).getRelatedTxId())
            .isEqualTo(carried.getCarriedTxId());
        assertThat(balance(b)).isEqualByComparingTo("-112903");
    }

    // ── 5) eski yozilmalar ta'miri (V100 dan oldin) ─────────────────────

    @Test
    void repair_sg551_chain_dryRun_apply_idempotent() {
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");
        dropCarried(b);
        Ids c = transfer(b, 700_000, "11.12.2026");
        dropCarried(c);
        assertThat(periods(c)).isEmpty();
        freeze(c, "12.12.2026");
        // xato qayta tiklandi: qaytarim 0
        assertThat(ledger(c, BalanceTransactionType.PERIOD_REFUND)).isEmpty();
        assertThat(balance(c)).isEqualByComparingTo("-700000");
        long cash = count("cash_transactions");
        long paid = count("payments");

        clock.setDate(d("14.12.2026"));
        Report dry = dryRun(c);
        Row r = row(dry, c);
        assertThat(dry.dryRun()).isTrue();
        assertThat(r.status()).isEqualTo("APPLIED");
        assertThat(r.action()).isEqualTo("CARRY_FREEZE_REFUND");
        assertThat(r.edgeKind()).isEqualTo("LEDGER");
        assertThat(r.sourceStudentGroupId()).isEqualTo(b.sg());
        assertThat(r.sourcePeriodId()).isEqualTo(periods(a).get(0).getId());
        assertThat(r.chainDepth()).isEqualTo(1);
        assertThat(r.state()).isEqualTo("FROZEN");
        assertThat(r.frozenFrom()).isEqualTo(d("12.12.2026"));
        assertThat(r.transferInAmount()).isEqualByComparingTo("-700000");
        assertThat(r.expectedRefund()).isEqualByComparingTo("541935");
        assertThat(r.balanceBefore()).isEqualByComparingTo("-700000");
        assertThat(r.balanceAfter()).isEqualByComparingTo("-158065");
        // dryRun hech narsa yozmaydi
        assertThat(periods(c)).isEmpty();
        assertThat(balance(c)).isEqualByComparingTo("-700000");
        // oraliq SG (o'zi ham ko'chgan) nomzod emas
        assertThat(row(dryRun(b), b).reasonCode()).isEqualTo("NOT_AFFECTED");

        Report applied = apply(c);
        Row ar = row(applied, c);
        assertThat(applied.applied()).isEqualTo(1);
        assertThat(applied.totalRefund()).isEqualByComparingTo("541935");
        assertThat(ar.expectedRefund()).isEqualByComparingTo(r.expectedRefund());
        assertThat(ar.balanceAfter()).isEqualByComparingTo(r.balanceAfter());
        BillingPeriod carried = carried(c);
        assertThat(ar.carriedPeriodId()).isEqualTo(carried.getId());
        assertThat(carried.getCarriedFromPeriodId()).isEqualTo(periods(a).get(0).getId());
        assertThat(carried.getStatus()).isEqualTo(BillingPeriodStatus.PARTIALLY_REFUNDED);
        BalanceTransaction refund = ledger(c, BalanceTransactionType.PERIOD_REFUND).get(0);
        assertThat(refund.getAmount()).isEqualByComparingTo("541935");
        assertThat(refund.getEffectiveDate()).isEqualTo(d("12.12.2026"));
        assertThat(refund.getRelatedTxId()).isEqualTo(ledger(c, BalanceTransactionType.TRANSFER_IN).get(0).getId());
        assertThat(refund.getNote()).startsWith(EnrollmentLifecycleService.NOTE_FREEZE_CARRIED_REPAIR);
        assertThat(balance(c)).isEqualByComparingTo("-158065");
        assertThat(count("cash_transactions")).isEqualTo(cash);
        assertThat(count("payments")).isEqualTo(paid);

        // idempotent
        Report again = apply(c);
        assertThat(again.applied()).isZero();
        assertThat(row(again, c).reasonCode()).isEqualTo("REPAIRED");
        assertThat(ledger(c, BalanceTransactionType.PERIOD_REFUND)).hasSize(1);
        assertThat(repair.repair(null, true).rows()).noneMatch(x -> x.studentGroupId().equals(c.sg()));
        // keyin sanani o'zgartirish ham ishlaydi (ta'mir qaytarimi muzlatish qaytarimi deb tan olinadi)
        fixtures.loginAs(UserRole.ADMIN);
        students.changeFreezeDate(c.student(), dateChange(c, "11.12.2026", "x"));
        assertThat(carried(c).getRefundedAmount()).isEqualByComparingTo("564516");
    }

    @Test
    void repair_sg483_singleTransfer() {
        Ids a = enroll(400_000, "15.11.2026");
        accrueOn(a, "15.11.2026");
        Ids b = transfer(a, 400_000, "25.11.2026");
        dropCarried(b);
        assertThat(sg(b.sg()).getPaymentStartDate()).isEqualTo(d("15.12.2026"));
        BalanceTransaction in = ledger(b, BalanceTransactionType.TRANSFER_IN).get(0);
        assertThat(in.getAmount()).isEqualByComparingTo("-400000");
        assertThat(in.getEffectiveDate()).isEqualTo(d("15.11.2026"));
        freeze(b, "01.12.2026");
        assertThat(balance(b)).isEqualByComparingTo("-400000");

        clock.setDate(d("14.12.2026"));
        Row r = row(dryRun(b), b);
        assertThat(r.chainDepth()).isZero();
        assertThat(r.periodStart()).isEqualTo(d("15.11.2026"));
        assertThat(r.periodEnd()).isEqualTo(d("14.12.2026"));
        assertThat(r.expectedRefund()).isEqualByComparingTo("186667");
        assertThat(r.balanceAfter()).isEqualByComparingTo("-213333");

        apply(b);
        assertThat(balance(b)).isEqualByComparingTo("-213333");
        assertThat(carried(b).getRefundedAmount()).isEqualByComparingTo("186667");
        assertThat(apply(b).applied()).isZero();
    }

    @Test
    void repair_activeAndLeft_carryOnly_noRefund() {
        // faol: faqat qator yoziladi (langar cheklovi va keyingi muzlatish uchun)
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");
        dropCarried(b);
        // chiqarilgan: qaytarim yo'q (§13 #3)
        Ids x = enroll(700_000, "05.12.2026");
        accrueOn(x, "05.12.2026");
        Ids y = transfer(x, 700_000, "10.12.2026");
        dropCarried(y);
        clock.setDate(d("12.12.2026"));
        fixtures.loginAs(UserRole.ADMIN);
        inTx(() -> lifecycle.leave(y.student(), y.group(), "LEFT", "Ketdi"));

        Report rep = apply(b, y);
        assertThat(rep.applied()).isEqualTo(2);
        assertThat(row(rep, b).action()).isEqualTo("CARRY");
        assertThat(row(rep, b).state()).isEqualTo("ACTIVE");
        assertThat(row(rep, y).action()).isEqualTo("CARRY");
        assertThat(row(rep, y).state()).isEqualTo("CLOSED");
        assertThat(rep.totalRefund()).isEqualByComparingTo("0");
        assertThat(balance(b)).isEqualByComparingTo("-700000");
        assertThat(balance(y)).isEqualByComparingTo("-700000");
        assertThat(carried(b).getStatus()).isEqualTo(BillingPeriodStatus.CHARGED);
        // endi langarni davr ichiga surish taqiqlanadi
        assertCode(() -> students.updatePaymentStartDate(b.student(), b.group(), d("20.12.2026"), null),
            "billing.anchor.overlap");
    }

    @Test
    void repair_endpoints_superAdminOnly() throws Exception {
        mvc.perform(get("/api/admin/repair/transfer-carried-periods").with(user("test-admin").roles("ADMIN")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/repair/transfer-carried-periods").with(user("test-sa").roles("SUPER_ADMIN")))
            .andExpect(status().isOk());
    }

    // ── 6) SQL (docs/ops/transfer-carried-periods.sql) ↔ Java ──────────

    @Test
    void detectionSql_matchesJava_onPostgres() throws Exception {
        boolean postgres = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) con ->
            con.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres")));
        Assumptions.assumeTrue(postgres, "faqat pgtest (PostgreSQL)");

        // 551 (zanjir, muzlatilgan), 483 (bitta, muzlatilgan), faol — barchasi V100 dan oldingi shaklda
        Ids a = enroll(700_000, "05.12.2026");
        accrueOn(a, "05.12.2026");
        Ids b = transfer(a, 700_000, "10.12.2026");
        dropCarried(b);
        Ids c = transfer(b, 700_000, "11.12.2026");
        dropCarried(c);
        freeze(c, "12.12.2026");
        Ids p = enroll(400_000, "15.11.2026");
        accrueOn(p, "15.11.2026");
        Ids q = transfer(p, 400_000, "25.11.2026");
        dropCarried(q);
        freeze(q, "01.12.2026");
        Ids x = enroll(700_000, "05.12.2026");
        accrueOn(x, "05.12.2026");
        Ids y = transfer(x, 700_000, "10.12.2026");
        dropCarried(y);
        clock.setDate(d("14.12.2026"));

        Map<Long, String> java = new HashMap<>();
        for (Row r : repair.repair(null, true).rows()) {
            String code = "SKIPPED".equals(r.status()) ? r.reasonCode() : "OK";
            String refund = "CARRY_RECALC".equals(r.action()) ? "?" : r.expectedRefund().stripTrailingZeros().toPlainString();
            java.put(r.studentGroupId(), code + ":" + refund + ":" + r.sourcePeriodId() + ":" + r.chainDepth());
        }

        String sql = Files.readString(Path.of("docs", "ops", "transfer-carried-periods.sql"), StandardCharsets.UTF_8);
        int from = sql.indexOf("WITH RECURSIVE");
        int to = sql.lastIndexOf(";", sql.indexOf("ROLLBACK;", from));
        List<Map<String, Object>> rows = jdbc.queryForList(sql.substring(from, to));
        Map<Long, String> fromSql = new HashMap<>();
        for (Map<String, Object> m : rows) {
            String izoh = Objects.toString(m.get("izoh"));
            String code = "OK".equals(izoh) || "RECALC".equals(izoh) ? "OK" : izoh;
            String refund = "RECALC".equals(izoh) ? "?"
                : new BigDecimal(m.get("kutilgan_qaytarim").toString()).stripTrailingZeros().toPlainString();
            fromSql.put(((Number) m.get("sg_id")).longValue(),
                code + ":" + refund + ":" + ((Number) m.get("manba_davr_id")).longValue() + ":" + m.get("zanjir"));
        }
        // RECALC belgisi faqat taxmin — Java tomonda summa "?" bo'lmasa ham SQL "?" bo'lishi mumkin
        fromSql.forEach((id, v) -> {
            if (v.contains(":?:") && java.containsKey(id)) {
                String[] j = java.get(id).split(":");
                java.put(id, j[0] + ":?:" + j[2] + ":" + j[3]);
            }
        });
        assertThat(fromSql).isEqualTo(java);
        assertThat(fromSql.get(c.sg())).isEqualTo("OK:541935:" + periods(a).get(0).getId() + ":1");
        assertThat(fromSql.get(q.sg())).isEqualTo("OK:186667:" + periods(p).get(0).getId() + ":0");
        assertThat(fromSql.get(y.sg())).isEqualTo("OK:0:" + periods(x).get(0).getId() + ":0");
    }
}
