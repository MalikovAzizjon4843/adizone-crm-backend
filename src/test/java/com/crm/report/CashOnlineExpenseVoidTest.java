package com.crm.report;

import com.crm.billing.AccrualService;
import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.ExpenseCreateDto;
import com.crm.dto.request.ExpenseRequest;
import com.crm.dto.request.IncomeCreateDto;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.request.TransferDto;
import com.crm.dto.response.CashChannelSummaryDto;
import com.crm.dto.response.CashTransactionDto;
import com.crm.entity.CashRegister;
import com.crm.entity.CashTransaction;
import com.crm.entity.enums.CashTransactionStatus;
import com.crm.entity.enums.CashTransactionType;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.UserRole;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import com.crm.repository.CashRegisterRepository;
import com.crm.repository.CashTransactionRepository;
import com.crm.service.CashRegisterService;
import com.crm.service.FinanceService;
import com.crm.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hodisa 2026-12-14: Chiqim formasida Online (CLICK/PAYME/UZUM) usuli yo'q edi → CARD tanlangan. Tekshiriladi:
 * qo'lda chiqim va o'tkazma onlayn usullarni qabul qiladi (Online chelagi kamayadi, Karta — yo'q); qo'lda yozuvni
 * SA bekor qiladi ({@code POST /transactions/{id}/void}) — REVERSAL, chelak qaytadi, asl yozuv o'chirilmaydi;
 * avtomatik yozuv va o'tkazma bekor qilinmaydi; rollar.
 */
class CashOnlineExpenseVoidTest extends AbstractBillingIT {

    private static final BigDecimal INCIDENT = new BigDecimal("53270001");

    @Autowired CashRegisterService cash;
    @Autowired CashRegisterRepository registerRepo;
    @Autowired CashTransactionRepository txRepo;
    @Autowired FinanceService finance;
    @Autowired PaymentService payments;
    @Autowired AccrualService accrual;
    @Autowired JdbcTemplate jdbc;

    // ── yordamchilar ────────────────────────────────────────────────────

    private CashTransactionDto income(Long reg, PaymentMethod m, BigDecimal amount) {
        IncomeCreateDto dto = new IncomeCreateDto();
        dto.setAmount(amount);
        dto.setPaymentMethod(m);
        dto.setTransactionType("Boshqa kirim");
        return cash.addIncome(reg, dto);
    }

    private CashTransactionDto expense(Long reg, String category, PaymentMethod m, BigDecimal amount) {
        ExpenseCreateDto dto = new ExpenseCreateDto();
        dto.setAmount(amount);
        dto.setPaymentMethod(m);
        dto.setCategory(category);
        dto.setNote("kassani to'g'rilash uchun");
        return cash.addExpense(reg, dto);
    }

    private List<CashTransactionDto> transfer(Long from, Long to, PaymentMethod m, long amount) {
        TransferDto t = new TransferDto();
        t.setFromCashRegisterId(from);
        t.setToCashRegisterId(to);
        t.setAmount(BigDecimal.valueOf(amount));
        t.setPaymentMethod(m);
        return cash.transfer(t);
    }

    private BigDecimal net(Long reg, String channel) {
        return cash.getBalance(reg).getByMethod().stream()
            .filter(c -> channel.equals(c.getChannel()))
            .map(CashChannelSummaryDto::getNet)
            .findFirst().orElseThrow();
    }

    private CashRegister register(Long id) {
        return inTx(() -> registerRepo.findById(id).orElseThrow());
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run)
            .isInstanceOf(CodedException.class)
            .satisfies(e -> assertThat(((CodedException) e).getCode()).isEqualTo(code));
    }

    private CashTransactionDto row(Long reg, Long txId) {
        return cash.getTransactions(reg, null, null, null, null, null, null, PageRequest.of(0, 100))
            .getContent().stream().filter(t -> t.getId().equals(txId)).findFirst().orElseThrow();
    }

    // ── 1. Chiqim: onlayn usullar ─────────────────────────────────────────

    @Test
    void manualExpense_onlineMethods_reduceOnlineBucket_notCard() {
        Long reg = fixtures.directorRegister();
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        income(reg, PaymentMethod.CLICK, BigDecimal.valueOf(300_000));
        income(reg, PaymentMethod.CARD, BigDecimal.valueOf(100_000));

        for (PaymentMethod m : List.of(PaymentMethod.CLICK, PaymentMethod.PAYME, PaymentMethod.UZUM)) {
            CashTransactionDto tx = expense(reg, "OTHER", m, BigDecimal.valueOf(100_000));
            assertThat(tx.getPaymentMethod()).isEqualTo(m);
            assertThat(tx.getChannelAmounts()).containsOnlyKeys("ONLINE");
            assertThat(tx.isManualEntry()).isTrue();
            assertThat(tx.isVoidable()).isTrue();
        }

        assertThat(net(reg, "ONLINE")).isEqualByComparingTo("0");
        assertThat(net(reg, "CARD")).isEqualByComparingTo("100000");     // Karta chelagi tegilmadi
        CashRegister r = register(reg);
        assertThat(r.getPlasticBalance()).isEqualByComparingTo("100000");
        assertThat(r.getCashBalance()).isEqualByComparingTo("0");
        assertThat(cash.getBalance(reg).isReconciled()).isTrue();
    }

    @Test
    void manualExpense_onlineMethod_allowedOnRegisterWithoutOnlineIncome_andByAdminOnOwnRegister() {
        Long reg = fixtures.cashRegister(false);                       // onlayn KIRIM qabul qilmaydi
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        assertThatThrownBy(() -> income(reg, PaymentMethod.CLICK, BigDecimal.TEN))
            .isInstanceOf(BadRequestException.class);                  // kirim qoidasi o'zgarmagan

        fixtures.loginAs(UserRole.ADMIN);                              // a'zo admin, DAILY kategoriya
        CashTransactionDto tx = expense(reg, "OTHER_DAILY", PaymentMethod.PAYME, BigDecimal.valueOf(5_000));
        assertThat(tx.getChannelAmounts()).containsOnlyKeys("ONLINE");
        fixtures.loginAs(UserRole.ACCOUNTANT);
        expense(reg, "OTHER_DAILY", PaymentMethod.UZUM, BigDecimal.valueOf(2_000));

        fixtures.loginAs(UserRole.SUPER_ADMIN);
        // Manfiy balans ruxsati o'zgarmagan: chiqim chelakni manfiyga tushiradi
        assertThat(net(reg, "ONLINE")).isEqualByComparingTo("-7000");
        assertThat(register(reg).getPlasticBalance()).isEqualByComparingTo("-7000");
    }

    // ── 2. O'tkazma: onlayn usullar (manba ham, qabul qiluvchi ham) ──────────

    @Test
    void transfer_onlineMethods_moveOnlineBucket_bothSides() {
        Long from = fixtures.directorRegister();
        Long to = fixtures.cashRegister(false);
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        income(from, PaymentMethod.CLICK, BigDecimal.valueOf(500_000));

        List<CashTransactionDto> legs = transfer(from, to, PaymentMethod.UZUM, 200_000);
        assertThat(legs).hasSize(2).allSatisfy(l -> {
            assertThat(l.getPaymentMethod()).isEqualTo(PaymentMethod.UZUM);
            assertThat(l.isManualEntry()).isTrue();
            assertThat(l.isVoidable()).isFalse();                       // o'tkazma void qilinmaydi
        });
        transfer(to, from, PaymentMethod.PAYME, 50_000);                // qaytarib: qabul qiluvchidan manbaga

        assertThat(net(from, "ONLINE")).isEqualByComparingTo("350000");
        assertThat(net(to, "ONLINE")).isEqualByComparingTo("150000");
        assertThat(net(from, "CARD")).isEqualByComparingTo("0");
        assertThat(register(from).getPlasticBalance()).isEqualByComparingTo("350000");
        assertThat(register(to).getPlasticBalance()).isEqualByComparingTo("150000");

        // O'tkazmada manfiy ruxsat yo'q — o'zgarmagan
        assertThatThrownBy(() -> transfer(to, from, PaymentMethod.CLICK, 150_001))
            .isInstanceOf(BadRequestException.class);
        // BANK — yangi yozuvda baribir qabul qilinmaydi
        assertCode(() -> transfer(from, to, PaymentMethod.BANK, 1_000), "payment.method.bankNotAccepted");
    }

    // ── 3. Void: hodisa qayta tiklanadi va tuzatiladi ──────────────────────

    @Test
    void incident_voidWrongCardExpense_restoresBuckets_thenOnlineExpenseZeroesOnline() {
        Long reg = fixtures.directorRegister();
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        income(reg, PaymentMethod.CLICK, INCIDENT);
        CashTransactionDto wrong = expense(reg, "OTHER", PaymentMethod.CARD, INCIDENT);
        assertThat(net(reg, "CARD")).isEqualByComparingTo("-53270001");
        assertThat(net(reg, "ONLINE")).isEqualByComparingTo("53270001");

        CashRegisterService.VoidResult result = cash.voidManualEntry(wrong.getId(), "  Usul xato: CARD o'rniga Online  ");

        // Asl yozuv o'chirilmagan va o'zgarmagan
        CashTransaction original = inTx(() -> txRepo.findById(wrong.getId()).orElseThrow());
        assertThat(original.getType()).isEqualTo(CashTransactionType.EXPENSE);
        assertThat(original.getStatus()).isEqualTo(CashTransactionStatus.COMPLETED);
        assertThat(original.getAmount()).isEqualByComparingTo(INCIDENT);
        assertThat(original.getPaymentMethod()).isEqualTo(PaymentMethod.CARD);
        // Teskari yozuv
        CashTransactionDto rev = result.reversal();
        assertThat(rev.getType()).isEqualTo(CashTransactionType.REVERSAL);
        assertThat(rev.getRelatedTxId()).isEqualTo(wrong.getId());
        assertThat(rev.getPaymentMethod()).isEqualTo(PaymentMethod.CARD);
        assertThat(rev.getSignedAmount()).isEqualByComparingTo("53270001");      // pul kassaga qaytdi
        assertThat(rev.getNote()).isEqualTo("Bekor qilindi (SA): Usul xato: CARD o'rniga Online");
        assertThat(rev.getCategory()).isEqualTo("OTHER");
        assertThat(rev.isManualEntry()).isFalse();
        assertThat(rev.isVoidable()).isFalse();
        assertThat(result.original().getReversedByTxId()).isEqualTo(rev.getId());
        assertThat(result.original().isVoidable()).isFalse();
        assertThat(result.warnings()).isEmpty();

        // Chelak qaytdi: Karta 0, Online hali +53,3 mln; saqlangan chelaklar mos
        assertThat(net(reg, "CARD")).isEqualByComparingTo("0");
        assertThat(net(reg, "ONLINE")).isEqualByComparingTo("53270001");
        assertThat(register(reg).getPlasticBalance()).isEqualByComparingTo("53270001");
        assertThat(cash.getBalance(reg).isReconciled()).isTrue();
        // Ro'yxatda: bekor qilingan, tugma yo'q
        CashTransactionDto listed = row(reg, wrong.getId());
        assertThat(listed.getReversedByTxId()).isEqualTo(rev.getId());
        assertThat(listed.isVoidable()).isFalse();
        // Kategoriya hisobotida "Boshqa yirik xarajat" netlandi
        assertThat(cash.getCategoryReport(reg, null, null))
            .noneMatch(c -> "OTHER".equals(c.getCategory()));

        // To'g'ri chiqim — Online usuli bilan: Online nolga tushadi
        expense(reg, "OTHER", PaymentMethod.CLICK, INCIDENT);
        assertThat(net(reg, "ONLINE")).isEqualByComparingTo("0");
        assertThat(net(reg, "CARD")).isEqualByComparingTo("0");
        assertThat(register(reg).getBalance()).isEqualByComparingTo("0");

        // Ikkinchi marta — 409
        assertCode(() -> cash.voidManualEntry(wrong.getId(), "yana"), "cash.void.alreadyVoided");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_transactions WHERE type = 'REVERSAL'", Long.class))
            .isEqualTo(1L);
    }

    @Test
    void voidManualIncome_bucketDecreases_mayGoNegative_warns() {
        Long reg = fixtures.directorRegister();
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        CashTransactionDto in = income(reg, PaymentMethod.CASH, BigDecimal.valueOf(80_000));
        expense(reg, "OTHER", PaymentMethod.CASH, BigDecimal.valueOf(50_000));

        CashRegisterService.VoidResult r = cash.voidManualEntry(in.getId(), "Ikki marta kiritilgan");
        assertThat(r.reversal().getSignedAmount()).isEqualByComparingTo("-80000");
        assertThat(r.warnings()).containsExactly("cash.negativeBalance");
        assertThat(net(reg, "CASH")).isEqualByComparingTo("-50000");
        assertThat(register(reg).getCashBalance()).isEqualByComparingTo("-50000");
    }

    @Test
    void void_reasonRequired_andNotFound() {
        Long reg = fixtures.directorRegister();
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        CashTransactionDto tx = expense(reg, "OTHER", PaymentMethod.CARD, BigDecimal.valueOf(1_000));
        assertCode(() -> cash.voidManualEntry(tx.getId(), null), "cash.void.reasonRequired");
        assertCode(() -> cash.voidManualEntry(tx.getId(), "   "), "cash.void.reasonRequired");
        assertCode(() -> cash.voidManualEntry(tx.getId(), "x".repeat(501)), "cash.void.reasonTooLong");
        assertThatThrownBy(() -> cash.voidManualEntry(999_999L, "sabab"))
            .isInstanceOf(com.crm.exception.ResourceNotFoundException.class);
        assertThat(net(reg, "CARD")).isEqualByComparingTo("-1000");     // hech narsa o'zgarmadi
    }

    // ── 4. Avtomatik yozuvlar va o'tkazma — rad etiladi ────────────────────

    @Test
    void void_automaticEntries_rejected() {
        Long reg = fixtures.directorRegister();
        Long payReg = fixtures.cashRegister(true);
        fixtures.loginAs(UserRole.SUPER_ADMIN);

        // O'quvchi to'lovi kirimi
        Long student = fixtures.student();
        Long group = fixtures.group(fixtures.course(700_000));
        Long sg = fixtures.enrollment(student, group).start(d("15.09.2026")).save();
        accrual.accrueUpTo(sg, d("15.09.2026"));
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        PaymentRequest p = new PaymentRequest();
        p.setStudentId(student);
        p.setGroupId(group);
        p.setAmount(BigDecimal.valueOf(300_000));
        p.setCashRegisterId(payReg);
        p.setPaymentMethod(PaymentMethod.CLICK);
        Long paymentId = payments.createPayment(p, null).getId();
        Long paymentTx = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE payment_id = ? AND type = 'INCOME'", Long.class, paymentId);
        assertCode(() -> cash.voidManualEntry(paymentTx, "sabab"), "cash.void.automatic");

        // Xarajat moduli (/api/finance/expenses) yozgan chiqim
        ExpenseRequest er = new ExpenseRequest();
        er.setCategory("RENT");
        er.setTitle("Dekabr ijarasi");
        er.setAmount(BigDecimal.valueOf(40_000));
        er.setExpenseDate(LocalDate.of(2026, 9, 15));
        er.setCashRegisterId(reg);
        er.setPaymentMethodForCash("CARD");
        finance.createExpense(er);
        Long moduleTx = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE category = 'RENT' AND type = 'EXPENSE'", Long.class);
        assertCode(() -> cash.voidManualEntry(moduleTx, "sabab"), "cash.void.automatic");

        // To'lov bekor qilinishi (REVERSAL) — ham avtomatik
        payments.cancelPayment(paymentId, "Xato");
        Long reversalTx = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE type = 'REVERSAL'", Long.class);
        assertCode(() -> cash.voidManualEntry(reversalTx, "sabab"), "cash.void.automatic");

        // Qo'lda o'tkazma — alohida kod (teskari o'tkazma qilinadi)
        Long other = fixtures.cashRegister(true);
        income(reg, PaymentMethod.CASH, BigDecimal.valueOf(10_000));
        List<CashTransactionDto> legs = transfer(reg, other, PaymentMethod.CASH, 10_000);
        assertCode(() -> cash.voidManualEntry(legs.get(0).getId(), "sabab"), "cash.void.transferNotSupported");
        assertCode(() -> cash.voidManualEntry(legs.get(1).getId(), "sabab"), "cash.void.transferNotSupported");

        // Belgisi yo'q eski yozuv (V104 qoidasiga tushmagan) — avtomatik deb hisoblanadi
        CashTransactionDto legacy = expense(reg, "OTHER", PaymentMethod.CARD, BigDecimal.valueOf(3_000));
        jdbc.update("UPDATE cash_transactions SET manual_entry = FALSE WHERE id = ?", legacy.getId());
        assertCode(() -> cash.voidManualEntry(legacy.getId(), "sabab"), "cash.void.automatic");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_transactions WHERE type = 'REVERSAL'", Long.class))
            .isEqualTo(1L);                                              // faqat to'lov bekor qilinishiniki
        // Ro'yxatda tugma faqat qo'lda kirim/chiqimda
        assertThat(row(payReg, paymentTx).isVoidable()).isFalse();
        assertThat(row(reg, moduleTx).isVoidable()).isFalse();
        assertThat(row(payReg, reversalTx).isVoidable()).isFalse();
        assertThat(row(reg, legacy.getId()).isVoidable()).isFalse();
    }

    // ── 5. Rollar ─────────────────────────────────────────────────────────

    @Test
    void void_roles_onlySuperAdmin_auditWritten() throws Exception {
        Long reg = fixtures.cashRegister(true);
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        CashTransactionDto tx = expense(reg, "OTHER_DAILY", PaymentMethod.CARD, BigDecimal.valueOf(7_000));
        String body = "{\"reason\":\"Usul xato\"}";

        for (String role : List.of("ADMIN", "ACCOUNTANT", "TEACHER", "TARGETOLOG")) {
            mvc.perform(post("/api/cash-registers/transactions/{id}/void", tx.getId())
                    .with(user("test-" + role.toLowerCase()).roles(role))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        }
        // Servis darajasida ham (controller'siz chaqiruv)
        fixtures.loginAs(UserRole.ADMIN);
        assertCode(() -> cash.voidManualEntry(tx.getId(), "sabab"), "cash.void.superAdminOnly");

        mvc.perform(post("/api/cash-registers/transactions/{id}/void", tx.getId())
                .with(user("test-super_admin").roles("SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("cash.void.reasonRequired"));
        mvc.perform(post("/api/cash-registers/transactions/{id}/void", tx.getId())
                .with(user("test-super_admin").roles("SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.original.id").value(tx.getId()))
            .andExpect(jsonPath("$.data.original.voidable").value(false))
            .andExpect(jsonPath("$.data.reversal.type").value("REVERSAL"))
            .andExpect(jsonPath("$.data.reversal.relatedTxId").value(tx.getId()));
        mvc.perform(post("/api/cash-registers/transactions/{id}/void", tx.getId())
                .with(user("test-super_admin").roles("SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("cash.void.alreadyVoided"));

        fixtures.loginAs(UserRole.SUPER_ADMIN);
        assertThat(net(reg, "CARD")).isEqualByComparingTo("0");
        assertThat(awaitAudit()).isEqualTo(1);
    }

    private int awaitAudit() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        Integer n = 0;
        while (System.currentTimeMillis() < deadline) {
            n = jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action = 'CASH_VOID'"
                + " AND entity_type = 'CashTransaction'", Integer.class);
            if (n != null && n > 0) {
                break;
            }
            Thread.sleep(50);
        }
        return n == null ? 0 : n;
    }
}
