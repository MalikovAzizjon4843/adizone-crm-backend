package com.crm.security;

import com.crm.audit.AuditRetentionJob;
import com.crm.telegram.HttpTelegramBotApi;
import com.crm.telegram.TelegramProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Audit saqlash muddati (2026-12-13: moliyaviy — abadiy, qolgani 365); bo'sh Telegram tokeni — xatosiz o'chiq. */
class AuditRetentionAndSecretsTest extends Phase5ItBase {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 2);

    @Autowired
    AuditRetentionJob retentionJob;

    private void log(String summary, String action, String entityType, int daysAgo) {
        jdbc.update("INSERT INTO audit_logs (action, entity_type, summary, created_at) VALUES (?, ?, ?, ?)",
            action, entityType, summary, TODAY.minusDays(daysAgo).atTime(12, 0));
    }

    @Test
    void financialKeptForever_regularKept365() {
        log("lead-100", "CREATE", "Lead", 100);
        log("lead-200", "STATUS_CHANGE", "Lead", 200);
        log("lead-400", "STATUS_CHANGE", "Lead", 400);        // oddiy, 365 dan eski — o'chadi
        log("login-370", "LOGIN_FAILED", null, 370);          // entity_type NULL — oddiy, o'chadi
        log("student-300", "UPDATE", "Student", 300);         // o'quvchi tahriri — oddiy, qoladi
        log("payment-2000", "PAYMENT", "Payment", 2000);      // moliyaviy — abadiy
        log("refund-900", "REFUND", "Student", 900);          // amal bo'yicha moliyaviy
        log("payroll-800", "UPDATE", "Payroll", 800);         // obyekt bo'yicha moliyaviy
        log("cash-700", "UPDATE", "CashTransaction", 700);
        log("expense-600", "CREATE", "Expense", 600);
        log("bonus-500", "UPDATE", "BonusPenalty", 500);
        log("handover-450", "UPDATE", "CashHandover", 450);

        retentionJob.purge(TODAY);

        List<String> left = jdbc.queryForList("SELECT summary FROM audit_logs ORDER BY summary", String.class);
        assertThat(left).containsExactly("bonus-500", "cash-700", "expense-600", "handover-450", "lead-100",
            "lead-200", "payment-2000", "payroll-800", "refund-900", "student-300");
    }

    @Test
    void blankTelegramToken_sendsNothing_noError() {
        TelegramProperties properties = new TelegramProperties();
        properties.setEnabled(true);
        properties.setBotToken("");
        HttpTelegramBotApi telegram = new HttpTelegramBotApi(properties, new ObjectMapper());
        assertThat(telegram.sendMessage(12345L, "salom", null)).isFalse();
        assertThat(telegram.send(12345L, "salom", null, false).ok()).isFalse();
    }
}
