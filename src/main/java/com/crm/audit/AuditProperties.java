package com.crm.audit;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
@ConfigurationProperties(prefix = "app.audit")
@Getter
@Setter
public class AuditProperties {

    /** false bo'lsa aspect umuman yuklanmaydi (@ConditionalOnProperty). */
    private boolean enabled = true;

    /**
     * Oddiy ANNOTATION yozuvlari shu kundan keyin kechasi o'chiriladi (2026-12-13: 365; avval Q14: 180).
     * 0 yoki manfiy — hech qachon o'chirilmaydi.
     */
    private int retentionDays = 365;

    /**
     * Moliyaviy yozuvlar (pastdagi amal yoki obyekt turlari: to'lov, kassa, xarajat, oylik, bonus/jarima) —
     * 2026-12-13 dan 0 = ABADIY saqlanadi (avval Q14: 365). 0 yoki manfiy — hech qachon o'chirilmaydi.
     */
    private int financialRetentionDays = 0;

    /** Shu amallardagi yozuv — moliyaviy (obyekt turidan qat'i nazar, masalan REFUND → Student). */
    private List<String> financialActions = new ArrayList<>(List.of(
        AuditAction.PAYMENT, AuditAction.PAYMENT_CANCEL, AuditAction.REFUND, AuditAction.CASH_VOID));

    /** Shu obyekt turlaridagi har qanday yozuv — moliyaviy. */
    private List<String> financialEntityTypes = new ArrayList<>(List.of(
        "Payment", "Payroll", "CashRegister", "CashTransaction", "Balance",
        "BonusPenalty", "SalaryRule", "Expense", "Income", "ExamRegistration", "CashHandover", "BookSale",
        "BookReceipt"));

    // ── Asinxron yozish (AuditRecorder) — chegaralangan navbat ──────────────────────────

    /** Doimiy oqimlar soni. */
    private int asyncCoreThreads = 2;

    /** Navbat to'lganda qo'shimcha ochiladigan oqimlar bilan birga eng ko'pi. */
    private int asyncMaxThreads = 4;

    /**
     * Saqlanishini kutayotgan yozuvlar navbati. To'lsa (va {@link #asyncMaxThreads} band bo'lsa) yangi yozuv
     * TASHLANADI: WARN log (sirsiz, ≤ 1 marta / 10 s) va {@code crm.audit.records.dropped} hisoblagichi. So'rov
     * hech qachon kutmaydi va buzilmaydi.
     */
    private int asyncQueueCapacity = 10_000;

    // ── Umumiy HTTP audit qatlami (V99, HttpAuditFilter) ─────────────────────────────────

    /** false — HTTP qatlami o'chiq (faqat @Audited yozuvlari, avvalgidek). */
    private boolean httpEnabled = true;

    /**
     * HTTP manbali ({@code source = HTTP}) yozuvlar shu kundan keyin kechasi o'chiriladi. 0 yoki manfiy — hech qachon.
     * ANNOTATION yozuvlariga tegmaydi (ular {@link #retentionDays} / {@link #financialRetentionDays} bo'yicha).
     */
    private int httpRetentionDays = 365;

    /**
     * Audit QILINMAYDIGAN yo'llar (Ant shabloni; {@code "GET /api/files/**"} — faqat shu metod) — tez-tez,
     * avtomatik chaqiriladigan yoki faqat hisoblaydigan (yozmaydigan) so'rovlar. Asoslash — docs/audit/api-inventory.md (2026-12-13, 4-qism).
     */
    private List<String> excludePaths = new ArrayList<>(List.of(
        // "Adizone Qo'ng'iroqlar" qurilmasi: sinxron, heartbeat, so'rov tasdig'i, yozuv yuklash — avtomatik, har daqiqa
        "/api/calls/app/sync",
        "/api/calls/app/heartbeat",
        "/api/calls/app/requests/*/ack",
        "/api/calls/app/calls/*/recording",
        // Tashqi webhook'lar (Meta, Telegram) — foydalanuvchi amali emas, o'z jurnali bor (meta_webhook_events)
        "/api/meta/webhook",
        "/api/telegram/webhook",
        // Token yangilash — har 24 soatda har bir ochiq oyna; Mini App kirishi — har ochilishda (initData)
        "/api/auth/refresh",
        "/api/app/auth",
        // "O'qildi" belgilari — har bildirishnoma / xabar ochilganda
        "/api/notices/*/read",
        "/api/notices/read-all",
        "/api/notifications/*/read",
        "/api/notifications/read-all",
        "/api/app/notices/*/read",
        "/api/app/chats/*/read",
        // UI yo'riqnoma (onboarding) belgilari — har sahifada
        "/api/users/me/onboarding",
        "/api/users/me/onboarding/**",
        // Faqat hisoblaydi, hech narsa yozmaydi (preview / validate) — forma har o'zgarganda
        "/api/payments/preview",
        "/api/students/*/freeze/preview",
        "/api/groups/*/promote/preview",
        "/api/leads/import/preview",
        "/api/students/import/validate",
        "/api/exams/*/calculate-payment",
        "/api/admin/billing/held/*/preview",
        // Ommaviy fayl ko'rish (rasm, hujjat) va ilova APK — GET, sahifa har ochilganda
        "GET /api/files/**",
        "GET /api/calls/download/**",
        "GET /api/calls/version"));

    /**
     * Shu GET yo'llari — eksport / yuklab olish: {@code EXPORT} amali bilan audit qilinadi.
     * Qolgan GET'lar (ro'yxat, ko'rish) audit qilinmaydi.
     */
    private List<String> exportPaths = new ArrayList<>(List.of(
        "/api/**/export",
        "/api/**/export/**",
        "/api/**/*.xlsx",
        "/api/**/*.csv",
        "/api/**/*.pdf",
        "/api/**/pdf",
        "/api/**/print",
        "/api/**/excel",
        "/api/**/download",
        "/api/import/template/**",
        "/api/students/import/template"));

    /** {@code request_summary} chegarasi (bayt, UTF-8). */
    private int summaryMaxBytes = 2048;

    /** JSON body shu hajmgacha keshlanadi (summary uchun); kattasi — faqat hajmi. */
    private int bodyCacheBytes = 65536;

    /** {@code GET /api/audit/export} — ko'pi bilan shuncha qator. */
    private int exportMaxRows = 50000;
}
