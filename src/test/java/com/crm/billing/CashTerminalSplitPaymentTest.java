package com.crm.billing;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.dto.request.IncomeCreateDto;
import com.crm.dto.request.PaymentRequest;
import com.crm.dto.response.CashBalanceDto;
import com.crm.dto.response.CashChannelSummaryDto;
import com.crm.dto.response.CashHandoverDto;
import com.crm.dto.response.CashHandoverPreviewDto;
import com.crm.dto.response.CashTransactionDto;
import com.crm.dto.response.FinanceReportResponse;
import com.crm.dto.response.PaymentPartDto;
import com.crm.dto.response.PaymentResponse;
import com.crm.entity.CashTransaction;
import com.crm.entity.Payment;
import com.crm.entity.enums.CashTransactionType;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.repository.CashTransactionRepository;
import com.crm.repository.PaymentRepository;
import com.crm.service.CashHandoverService;
import com.crm.service.CashRegisterService;
import com.crm.service.FinanceService;
import com.crm.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V96: "Naqd + terminal" ({@link PaymentMethod#CASH_AND_TERMINAL}) — 700 000 = 400 000 naqd + 300 000 terminal.
 * Naqd qism kassaning naqd chelagiga va CASH kanaliga, terminal qism plastik chelakka va TERMINAL kanaliga; kunlik
 * topshirish va moliya hisobotida ham shunday; chekda (PaymentResponse.parts) ikki qator; bekor qilish ikkalasini
 * birga teskari yozadi.
 */
class CashTerminalSplitPaymentTest extends AbstractBillingIT {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 15);   // AbstractBillingIT soati
    private static final LocalDate FROM = LocalDate.of(2000, 1, 1);
    private static final LocalDate TO = LocalDate.of(2100, 12, 31);

    @Autowired PaymentService payments;
    @Autowired AccrualService accrual;
    @Autowired CashRegisterService cash;
    @Autowired CashHandoverService handovers;
    @Autowired FinanceService finance;
    @Autowired PaymentRepository paymentRepository;
    @Autowired CashTransactionRepository transactionRepository;
    @Autowired JdbcTemplate jdbc;

    private record Ids(Long student, Long group) {
    }

    private Ids enrollment() {
        Long student = fixtures.student();
        Long group = fixtures.group(fixtures.course(700_000));
        Long sg = fixtures.enrollment(student, group).start(TODAY).save();
        accrual.accrueUpTo(sg, TODAY);
        return new Ids(student, group);
    }

    private static PaymentRequest split(Ids ids, Long register, Long cashPart, Long terminalPart) {
        PaymentRequest r = new PaymentRequest();
        r.setStudentId(ids.student());
        r.setGroupId(ids.group());
        r.setAmount(BigDecimal.valueOf(700_000));
        r.setCashRegisterId(register);
        r.setPaymentMethod(PaymentMethod.CASH_AND_TERMINAL);
        r.setCashPart(cashPart != null ? BigDecimal.valueOf(cashPart) : null);
        r.setTerminalPart(terminalPart != null ? BigDecimal.valueOf(terminalPart) : null);
        return r;
    }

    private static CashChannelSummaryDto channel(List<CashChannelSummaryDto> rows, String c) {
        return rows.stream().filter(r -> c.equals(r.getChannel())).findFirst().orElseThrow();
    }

    private static CashHandoverDto.Line line(List<CashHandoverDto.Line> lines, PaymentMethod m) {
        return lines.stream().filter(l -> l.getPaymentMethod() == m).findFirst().orElseThrow();
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOf(CodedException.class)
            .extracting(e -> ((CodedException) e).getCode()).isEqualTo(code);
    }

    private boolean postgres() {
        return "PostgreSQL".equals(jdbc.execute(
            (ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName()));
    }

    @Test
    void create_partsToCashAndTerminal_registerReportHandoverReceipt() throws Exception {
        Long reg = fixtures.cashRegister(false);
        Ids ids = enrollment();
        fixtures.loginAs(UserRole.ACCOUNTANT);

        PaymentResponse res = payments.createPayment(split(ids, reg, 400_000L, 300_000L), null);

        // Chek: ikki qator + jami (cashAmount)
        assertThat(res.getPaymentMethod()).isEqualTo(PaymentMethod.CASH_AND_TERMINAL);
        assertThat(res.getPaymentMethodLabel()).isEqualTo("Naqd + terminal");
        assertThat(res.getCashAmount()).isEqualByComparingTo("700000");
        assertThat(res.getParts()).extracting(PaymentPartDto::getMethod)
            .containsExactly(PaymentMethod.CASH, PaymentMethod.TERMINAL);
        assertThat(res.getParts()).extracting(PaymentPartDto::getLabel).containsExactly("Naqd", "Terminal");
        assertThat(res.getParts().get(0).getAmount()).isEqualByComparingTo("400000");
        assertThat(res.getParts().get(1).getAmount()).isEqualByComparingTo("300000");
        Payment saved = inTx(() -> paymentRepository.findById(res.getId()).orElseThrow());
        assertThat(saved.getSplitCashPart()).isEqualByComparingTo("400000");
        assertThat(saved.getSplitTerminalPart()).isEqualByComparingTo("300000");

        // Kassa chelaklari: naqd — 400k, plastik — 300k; kanallar CASH / TERMINAL
        CashBalanceDto b = cash.getBalance(reg);
        assertThat(b.getCashBalance()).isEqualByComparingTo("400000");
        assertThat(b.getPlasticBalance()).isEqualByComparingTo("300000");
        assertThat(channel(b.getByMethod(), "CASH").getNet()).isEqualByComparingTo("400000");
        assertThat(channel(b.getByMethod(), "TERMINAL").getNet()).isEqualByComparingTo("300000");
        assertThat(channel(b.getByMethod(), "CARD").getNet()).isEqualByComparingTo("0");
        assertThat(channel(b.getByMethod(), "TERMINAL").getMethods()).contains("CASH_AND_TERMINAL");
        assertThat(b.isReconciled()).isTrue();

        // Kassa yozuvi: card_part = terminal qism; DTO da terminalPart, kanal filtri ikkalasida
        List<CashTransactionDto> terminalRows = cash.getTransactions(reg, null, null, null, null, null, null,
            "TERMINAL", PageRequest.of(0, 50)).getContent();
        assertThat(terminalRows).hasSize(1);
        CashTransactionDto row = terminalRows.get(0);
        assertThat(row.getCashPart()).isEqualByComparingTo("400000");
        assertThat(row.getTerminalPart()).isEqualByComparingTo("300000");
        assertThat(row.getCardPart()).isNull();
        assertThat(row.getChannelAmounts()).containsOnlyKeys("CASH", "TERMINAL");
        assertThat(cash.getTransactions(reg, null, null, null, null, null, null, "CASH",
            PageRequest.of(0, 50)).getContent()).hasSize(1);
        assertThat(cash.getTransactions(reg, null, null, null, null, null, null, "CARD",
            PageRequest.of(0, 50)).getContent()).isEmpty();

        // Moliya hisoboti
        FinanceReportResponse report = finance.getFinanceReport(FROM, TO);
        assertThat(report.getIncomeByMethod().get("CASH")).isEqualByComparingTo("400000");
        assertThat(report.getIncomeByMethod().get("TERMINAL")).isEqualByComparingTo("300000");
        assertThat(report.getIncomeByMethod().get("CARD")).isEqualByComparingTo("0");

        // Kunlik topshirish: aniq usullar CASH va TERMINAL, SPLIT usul qatori yo'q
        CashHandoverPreviewDto preview = handovers.preview(reg);
        assertThat(preview.getLines()).extracting(CashHandoverDto.Line::getPaymentMethod)
            .containsExactlyInAnyOrder(PaymentMethod.CASH, PaymentMethod.TERMINAL);
        assertThat(line(preview.getLines(), PaymentMethod.CASH).getExpectedNet()).isEqualByComparingTo("400000");
        assertThat(line(preview.getLines(), PaymentMethod.TERMINAL).getExpectedNet()).isEqualByComparingTo("300000");
        assertThat(preview.getExpectedCash()).isEqualByComparingTo("400000");

        // Chekni qayta chop etish (o'quvchi to'lovlari ro'yxati) — qismlar JSON da
        mvc.perform(get("/api/payments/student/{id}", ids.student())
                .with(user("test-accountant").roles("ACCOUNTANT")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[0].paymentMethod").value("CASH_AND_TERMINAL"))
            .andExpect(jsonPath("$.data[0].parts.length()").value(2))
            .andExpect(jsonPath("$.data[0].parts[0].method").value("CASH"))
            .andExpect(jsonPath("$.data[0].parts[0].amount").value(400000.0))
            .andExpect(jsonPath("$.data[0].parts[1].method").value("TERMINAL"))
            .andExpect(jsonPath("$.data[0].parts[1].amount").value(300000.0));

        // Usullar ro'yxatida UI nomi
        mvc.perform(get("/api/enums/payment-methods").with(user("test-accountant").roles("ACCOUNTANT")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data[?(@.value == 'CASH_AND_TERMINAL')].label").value("Naqd + terminal"));
    }

    @Test
    void create_rejectsZeroNegativeMissingParts_andSumMismatch_nothingBooked() {
        Long reg = fixtures.cashRegister(false);
        Ids ids = enrollment();
        fixtures.loginAs(UserRole.ACCOUNTANT);

        assertCode(() -> payments.createPayment(split(ids, reg, 0L, 700_000L), null), "payment.split.partPositive");
        assertCode(() -> payments.createPayment(split(ids, reg, 700_000L, 0L), null), "payment.split.partPositive");
        assertCode(() -> payments.createPayment(split(ids, reg, 800_000L, -100_000L), null),
            "payment.split.partPositive");
        assertCode(() -> payments.createPayment(split(ids, reg, 400_000L, null), null), "payment.split.partPositive");
        assertCode(() -> payments.createPayment(split(ids, reg, null, 300_000L), null), "payment.split.partPositive");
        assertCode(() -> payments.createPayment(split(ids, reg, 400_000L, 200_000L), null),
            "payment.split.terminalMismatch");

        assertThat(inTx(() -> paymentRepository.count())).isZero();
        CashBalanceDto b = cash.getBalance(reg);
        assertThat(b.getCashBalance()).isEqualByComparingTo("0");
        assertThat(b.getPlasticBalance()).isEqualByComparingTo("0");

        // Kassaga qo'lda kirim ham xuddi shu qoida (card_part = terminal qism): 0 qism — 400
        fixtures.loginAs(UserRole.SUPER_ADMIN);
        IncomeCreateDto dto = new IncomeCreateDto();
        dto.setAmount(BigDecimal.valueOf(100_000));
        dto.setPaymentMethod(PaymentMethod.CASH_AND_TERMINAL);
        dto.setCashPart(BigDecimal.valueOf(100_000));
        dto.setCardPart(BigDecimal.ZERO);
        dto.setTransactionType("Boshqa kirim");
        assertThatThrownBy(() -> cash.addIncome(reg, dto)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("noldan katta");
        dto.setCardPart(BigDecimal.valueOf(40_000));
        dto.setCashPart(BigDecimal.valueOf(60_000));
        cash.addIncome(reg, dto);
        CashBalanceDto after = cash.getBalance(reg);
        assertThat(after.getCashBalance()).isEqualByComparingTo("60000");
        assertThat(after.getPlasticBalance()).isEqualByComparingTo("40000");
        assertThat(channel(after.getByMethod(), "TERMINAL").getNet()).isEqualByComparingTo("40000");
    }

    @Test
    void cancel_reversesBothParts_registerChannelsHandover_receiptKeepsParts() {
        Long reg = fixtures.cashRegister(false);
        Ids ids = enrollment();
        fixtures.loginAs(UserRole.ACCOUNTANT);
        // Eski mijoz: terminal qism cardPart da — terminalPart yo'q bo'lsa shu olinadi
        PaymentRequest r = split(ids, reg, 400_000L, null);
        r.setCardPart(BigDecimal.valueOf(300_000));
        Long paymentId = payments.createPayment(r, null).getId();

        fixtures.loginAs(UserRole.SUPER_ADMIN);
        PaymentResponse cancelled = payments.cancelPayment(paymentId, "Xato kiritildi");
        assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(cancelled.getParts()).hasSize(2);

        CashBalanceDto b = cash.getBalance(reg);
        assertThat(b.getCashBalance()).isEqualByComparingTo("0");
        assertThat(b.getPlasticBalance()).isEqualByComparingTo("0");
        assertThat(channel(b.getByMethod(), "CASH").getIncomeReversed()).isEqualByComparingTo("400000");
        assertThat(channel(b.getByMethod(), "TERMINAL").getIncomeReversed()).isEqualByComparingTo("300000");
        assertThat(channel(b.getByMethod(), "CASH").getNet()).isEqualByComparingTo("0");
        assertThat(channel(b.getByMethod(), "TERMINAL").getNet()).isEqualByComparingTo("0");
        assertThat(b.isReconciled()).isTrue();

        List<CashTransaction> rows = inTx(() -> transactionRepository.findAll().stream()
            .filter(t -> paymentId.equals(t.getPaymentId())).toList());
        CashTransaction reversal = rows.stream().filter(t -> t.getType() == CashTransactionType.REVERSAL)
            .findFirst().orElseThrow();
        assertThat(reversal.getPaymentMethod()).isEqualTo(PaymentMethod.CASH_AND_TERMINAL);
        assertThat(reversal.getCashPart()).isEqualByComparingTo("400000");
        assertThat(reversal.getCardPart()).isEqualByComparingTo("300000");

        FinanceReportResponse report = finance.getFinanceReport(FROM, TO);
        assertThat(report.getIncomeByMethod().get("CASH")).isEqualByComparingTo("0");
        assertThat(report.getIncomeByMethod().get("TERMINAL")).isEqualByComparingTo("0");

        fixtures.loginAs(UserRole.ACCOUNTANT);
        CashHandoverPreviewDto preview = handovers.preview(reg);
        CashHandoverDto.Line cashLine = line(preview.getLines(), PaymentMethod.CASH);
        CashHandoverDto.Line terminalLine = line(preview.getLines(), PaymentMethod.TERMINAL);
        assertThat(cashLine.getExpectedIn()).isEqualByComparingTo("400000");
        assertThat(cashLine.getExpectedOut()).isEqualByComparingTo("400000");
        assertThat(terminalLine.getExpectedIn()).isEqualByComparingTo("300000");
        assertThat(terminalLine.getExpectedOut()).isEqualByComparingTo("300000");
        assertThat(terminalLine.getExpectedNet()).isEqualByComparingTo("0");
    }

    @Test
    void existingMethods_unchanged_noParts_andDbChecksOnPostgres() {
        Long reg = fixtures.cashRegister(false);
        Ids ids = enrollment();
        fixtures.loginAs(UserRole.ACCOUNTANT);
        PaymentRequest plain = split(ids, reg, null, null);
        plain.setPaymentMethod(PaymentMethod.CASH);
        plain.setAmount(BigDecimal.valueOf(300_000));
        PaymentResponse cashPayment = payments.createPayment(plain, null);
        assertThat(cashPayment.getParts()).isEmpty();
        assertThat(cashPayment.getSplitCashPart()).isNull();
        Payment saved = inTx(() -> paymentRepository.findById(cashPayment.getId()).orElseThrow());
        assertThat(saved.getSplitCashPart()).isNull();
        assertThat(saved.getSplitTerminalPart()).isNull();

        if (!postgres()) {
            return;   // CHECK lar faqat V96 da (pgtest profili migratsiyani bajaradi)
        }
        // ck_payments_split_parts: bitta qism / yig'indi cash_amount ga teng emas — rad
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payments SET split_cash_part = 100000 WHERE id = ?", cashPayment.getId()))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE payments SET split_cash_part = 100000, split_terminal_part = 100000 WHERE id = ?",
                cashPayment.getId()))
            .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE payments SET split_cash_part = 100000, split_terminal_part = 200000 WHERE id = ?",
            cashPayment.getId());
        // ck_cash_transactions_cash_terminal: CASH_AND_TERMINAL da 0 qism — rad
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE cash_transactions SET payment_method = 'CASH_AND_TERMINAL', cash_part = 300000, card_part = 0"
                    + " WHERE payment_id = ?", cashPayment.getId()))
            .isInstanceOf(DataIntegrityViolationException.class);
        // NULL qism ham rad (NULL ifoda CHECK ni o'tkazib yubormasin)
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE cash_transactions SET payment_method = 'CASH_AND_TERMINAL', cash_part = 300000, card_part = NULL"
                    + " WHERE payment_id = ?", cashPayment.getId()))
            .isInstanceOf(DataIntegrityViolationException.class);
    }
}
