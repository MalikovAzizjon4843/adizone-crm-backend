package com.crm.report;

import com.crm.billing.AccrualService;
import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.ExpenseCreateDto;
import com.crm.dto.request.ExpenseRequest;
import com.crm.dto.request.IncomeCreateDto;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.request.TransferDto;
import com.crm.dto.response.CashTransactionDto;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.service.CashRegisterService;
import com.crm.service.FinanceService;
import com.crm.service.PaymentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Haqiqiy PostgreSQL (faqat pgtest profili; H2 da o'tkazib yuboriladi): V104 eski yozuvlarni qo'lda / avtomatik deb
 * belgilaydi (idempotent), belgilangan eski qo'lda chiqim SA tomonidan bekor qilinadi; docs/ops/cash-online-expense-diag.sql
 * READ ONLY sessiyada ishlaydi va 14.12.2026 chiqimlarini holati bilan ko'rsatadi.
 */
class CashManualEntryPgTest extends AbstractBillingIT {

    private static final Path V104 = Path.of("src", "main", "resources", "db", "migration", "V104__cash_manual_entry.sql");
    private static final Path DIAG = Path.of("docs", "ops", "cash-online-expense-diag.sql");

    @Autowired CashRegisterService cash;
    @Autowired FinanceService finance;
    @Autowired PaymentService payments;
    @Autowired AccrualService accrual;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void onlyPostgres() {
        assumeTrue(jdbc.execute((ConnectionCallback<Boolean>) c ->
            c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres")),
            "faqat pgtest profili (PostgreSQL)");
    }

    @AfterEach
    void restoreSchema() {
        // V104 qayta bajarilgan bo'lsa ham shu holat; test o'rtada yiqilsa ham ustun keyingi testlar uchun tiklanadi
        if (isPostgres()) {
            jdbc.update("UPDATE cash_transactions SET manual_entry = FALSE WHERE manual_entry IS NULL");
            jdbc.execute("ALTER TABLE cash_transactions ALTER COLUMN manual_entry SET DEFAULT FALSE");
            jdbc.execute("ALTER TABLE cash_transactions ALTER COLUMN manual_entry SET NOT NULL");
        }
    }

    private boolean isPostgres() {
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) c ->
            c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres")));
    }

    private CashTransactionDto income(Long reg, PaymentMethod m, long amount, String name) {
        IncomeCreateDto dto = new IncomeCreateDto();
        dto.setAmount(BigDecimal.valueOf(amount));
        dto.setPaymentMethod(m);
        dto.setTransactionType(name);
        return cash.addIncome(reg, dto);
    }

    private CashTransactionDto expense(Long reg, String category, PaymentMethod m, long amount, LocalDate date) {
        ExpenseCreateDto dto = new ExpenseCreateDto();
        dto.setAmount(BigDecimal.valueOf(amount));
        dto.setPaymentMethod(m);
        dto.setCategory(category);
        dto.setTransactionDate(date);
        dto.setNote("kassani to'g'rilash uchun");
        return cash.addExpense(reg, dto);
    }

    private Boolean flag(Long txId) {
        return jdbc.queryForObject("SELECT manual_entry FROM cash_transactions WHERE id = ?", Boolean.class, txId);
    }

    // ── V104: eski yozuvlar ─────────────────────────────────────────────

    @Test
    void v104_backfillsLegacyRows_conservatively_idempotent_thenVoidWorks() throws Exception {
        Long dir = fixtures.directorRegister();
        Long adm = fixtures.cashRegister(true);
        fixtures.loginAs(UserRole.SUPER_ADMIN);

        Long manualIncome = income(dir, PaymentMethod.CLICK, 500_000, "Boshqa kirim").getId();
        Long manualExpense = expense(dir, "OTHER", PaymentMethod.CARD, 120_000, null).getId();
        Long dailyExpense = expense(adm, "OTHER_DAILY", PaymentMethod.CASH, 3_000, null).getId();
        Long oldPaymentIncome = income(adm, PaymentMethod.CASH, 70_000, "O'quvchi to'lovi").getId();
        TransferDto t = new TransferDto();
        t.setFromCashRegisterId(dir);
        t.setToCashRegisterId(adm);
        t.setAmount(BigDecimal.valueOf(10_000));
        t.setPaymentMethod(PaymentMethod.CLICK);
        List<CashTransactionDto> legs = cash.transfer(t);

        // Xarajat moduli: nomi "Kategoriya: sarlavha", expenses da qatori bor
        ExpenseRequest er = new ExpenseRequest();
        er.setCategory("RENT");
        er.setTitle("Ijara");
        er.setAmount(BigDecimal.valueOf(40_000));
        er.setExpenseDate(LocalDate.of(2026, 9, 15));
        er.setCashRegisterId(dir);
        er.setPaymentMethodForCash("CARD");
        finance.createExpense(er);
        Long moduleExpense = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE category = 'RENT'", Long.class);
        // Modul yozuvi nomi kategoriya nomiga teng bo'lsa ham — expenses qatori bilan ajratiladi
        jdbc.update("UPDATE cash_transactions SET transaction_name = 'Ijara' WHERE id = ?", moduleExpense);

        // O'quvchi to'lovi (payment_id) va uning bekor qilinishi (REVERSAL)
        Long student = fixtures.student();
        Long group = fixtures.group(fixtures.course(700_000));
        Long sg = fixtures.enrollment(student, group).start(d("15.09.2026")).save();
        accrual.accrueUpTo(sg, d("15.09.2026"));
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        PaymentRequest p = new PaymentRequest();
        p.setStudentId(student);
        p.setGroupId(group);
        p.setAmount(BigDecimal.valueOf(300_000));
        p.setCashRegisterId(adm);
        p.setPaymentMethod(PaymentMethod.CASH);
        Long paymentId = payments.createPayment(p, null).getId();
        payments.cancelPayment(paymentId, "Xato");
        Long paymentIncome = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE payment_id = ? AND type = 'INCOME'", Long.class, paymentId);
        Long paymentReversal = jdbc.queryForObject(
            "SELECT id FROM cash_transactions WHERE payment_id = ? AND type = 'REVERSAL'", Long.class, paymentId);

        // Ilova belgilari (yangi jar): qo'lda — TRUE, qolgani — FALSE
        assertThat(flag(manualExpense)).isTrue();
        assertThat(flag(legs.get(1).getId())).isTrue();
        assertThat(flag(moduleExpense)).isFalse();
        assertThat(flag(paymentIncome)).isFalse();
        assertThat(flag(paymentReversal)).isFalse();

        // Hammasini "V104 dan oldingi" holatga qaytaramiz
        jdbc.execute("ALTER TABLE cash_transactions ALTER COLUMN manual_entry DROP NOT NULL");
        jdbc.execute("ALTER TABLE cash_transactions ALTER COLUMN manual_entry DROP DEFAULT");
        jdbc.update("UPDATE cash_transactions SET manual_entry = NULL");

        jdbc.execute(Files.readString(V104));

        assertThat(flag(manualIncome)).isTrue();
        assertThat(flag(manualExpense)).isTrue();
        assertThat(flag(dailyExpense)).isTrue();
        assertThat(flag(legs.get(0).getId())).isTrue();
        assertThat(flag(legs.get(1).getId())).isTrue();
        assertThat(flag(oldPaymentIncome)).isFalse();                  // "O'quvchi to'lovi" — eski to'lov kirimi
        assertThat(flag(moduleExpense)).isFalse();
        assertThat(flag(paymentIncome)).isFalse();
        assertThat(flag(paymentReversal)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_transactions WHERE manual_entry IS NULL", Long.class))
            .isZero();
        assertThat(jdbc.queryForObject("""
            SELECT is_nullable || '|' || COALESCE(column_default, '') FROM information_schema.columns
             WHERE table_name = 'cash_transactions' AND column_name = 'manual_entry'""", String.class))
            .isEqualTo("NO|false");

        // Idempotent: qayta bajarish hech narsani o'zgartirmaydi
        String before = jdbc.queryForList("SELECT id, manual_entry FROM cash_transactions ORDER BY id").toString();
        jdbc.execute(Files.readString(V104));
        assertThat(jdbc.queryForList("SELECT id, manual_entry FROM cash_transactions ORDER BY id").toString())
            .isEqualTo(before);

        // Belgilangan eski qo'lda chiqim — bekor qilinadi; modul yozuvi — yo'q
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        CashRegisterService.VoidResult r = cash.voidManualEntry(manualExpense, "Usul xato");
        assertThat(r.reversal().getRelatedTxId()).isEqualTo(manualExpense);
        assertThatThrownBy(() -> cash.voidManualEntry(moduleExpense, "sabab"))
            .isInstanceOf(CodedException.class)
            .satisfies(e -> assertThat(((CodedException) e).getCode()).isEqualTo("cash.void.automatic"));
        assertThat(flag(r.reversal().getId())).isFalse();
    }

    // ── Diag skripti ─────────────────────────────────────────────────────

    @Test
    void diagScript_readOnly_listsDecember14Expenses_withVoidState() throws Exception {
        clock.setDate(LocalDate.of(2026, 12, 16));
        Long dir = fixtures.directorRegister();
        jdbc.update("UPDATE cash_registers SET name = 'Direktor kassasi' WHERE id = ?", dir);
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        LocalDate day = LocalDate.of(2026, 12, 14);
        income(dir, PaymentMethod.CLICK, 53_270_001, "Boshqa kirim");
        Long a = expense(dir, "OTHER", PaymentMethod.CASH, 1_000, day).getId();
        Long b = expense(dir, "OTHER", PaymentMethod.TERMINAL, 2_000, day).getId();
        Long wrong = expense(dir, "OTHER", PaymentMethod.CARD, 53_270_001, day).getId();
        expense(dir, "OTHER", PaymentMethod.CASH, 5_000, LocalDate.of(2026, 12, 13));   // boshqa kun
        Long reversal = cash.voidManualEntry(wrong, "Usul xato").reversal().getId();

        List<List<Map<String, Object>>> results = runDiag();

        // 0) kassa, 1) guruhlar bo'yicha qoldiq, 2) 14.12 chiqimlari, 3) qisqacha
        assertThat(results).hasSize(4);
        assertThat(results.get(0)).singleElement().satisfies(r -> assertThat(r.get("name")).isEqualTo("Direktor kassasi"));
        Map<String, Object> bal = results.get(1).get(0);
        assertThat(new BigDecimal(bal.get("online_net").toString())).isEqualByComparingTo("53270001");
        assertThat(new BigDecimal(bal.get("card_net").toString())).isEqualByComparingTo("0");
        assertThat(new BigDecimal(bal.get("terminal_net").toString())).isEqualByComparingTo("-2000");
        assertThat(new BigDecimal(bal.get("cash_net").toString())).isEqualByComparingTo("-6000");
        assertThat(new BigDecimal(bal.get("plastic_diff").toString())).isEqualByComparingTo("0");
        assertThat(new BigDecimal(bal.get("cash_diff").toString())).isEqualByComparingTo("0");

        List<Map<String, Object>> day14 = results.get(2);
        assertThat(day14).extracting(r -> ((Number) r.get("id")).longValue()).containsExactly(a, b, wrong);
        Map<String, Object> w = day14.get(2);
        assertThat(w.get("usul")).isEqualTo("CARD");
        assertThat(new BigDecimal(w.get("summa").toString())).isEqualByComparingTo("53270001");
        assertThat(w.get("kategoriya_nomi")).isEqualTo("Boshqa yirik xarajat");
        assertThat(w.get("holat").toString()).startsWith("BEKOR QILINGAN (REVERSAL #" + reversal);
        assertThat(w.get("manual_entry")).isEqualTo("true");
        assertThat(day14.get(0).get("holat")).isEqualTo("COMPLETED");
    }

    /** Skriptni bitta ulanishda bajaradi, hamma natija to'plamlarini yig'adi; READ ONLY tekshiriladi va tiklanadi. */
    private List<List<Map<String, Object>>> runDiag() throws Exception {
        String sql = Files.readString(DIAG);
        assertThat(sql).startsWith("SET default_transaction_read_only = on;");
        return jdbc.execute((ConnectionCallback<List<List<Map<String, Object>>>>) c -> {
            List<List<Map<String, Object>>> out = new ArrayList<>();
            try (Statement st = c.createStatement()) {
                boolean isResult = st.execute(sql);
                while (true) {
                    if (isResult) {
                        try (ResultSet rs = st.getResultSet()) {
                            out.add(rows(rs));
                        }
                    } else if (st.getUpdateCount() == -1) {
                        break;
                    }
                    isResult = st.getMoreResults();
                }
                // Sessiya haqiqatan ham faqat o'qiydi
                assertThatThrownBy(() -> st.execute("UPDATE cash_registers SET name = name WHERE id = -1"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("read-only");
            } finally {
                try (Statement reset = c.createStatement()) {
                    reset.execute("SET default_transaction_read_only = off");
                }
            }
            return out;
        });
    }

    private static List<Map<String, Object>> rows(ResultSet rs) throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        int n = rs.getMetaData().getColumnCount();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= n; i++) {
                row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
            }
            out.add(row);
        }
        return out;
    }
}
