package com.crm.entity.enums;

import java.util.Locale;
import java.util.Map;

/**
 * Loyihadagi YAGONA to'lov usuli ro'yxati.
 * Payment, CashTransaction va Payroll shu ro'yxatdan foydalanadi.
 *
 * <p>Kassa chelagi ({@link CashBucket}) ham shu yerda belgilanadi — servislarda
 * qo'lda yozilgan ro'yxat bo'lmasligi uchun.
 */
public enum PaymentMethod {

    CASH("Naqd", "💵", CashBucket.CASH, false),
    CARD("Karta", "💳", CashBucket.NON_CASH, false),
    CLICK("Click", "📱", CashBucket.NON_CASH, true),
    PAYME("Payme", "🔷", CashBucket.NON_CASH, true),
    UZUM("Uzum", "🟠", CashBucket.NON_CASH, true),
    TERMINAL("Terminal", "🖥️", CashBucket.NON_CASH, false),
    /**
     * Faqat eski yozuvlar uchun (V78 ularni TERMINAL ga o'tkazadi): yangi to'lov, xarajat va kassa yozuvida
     * qabul qilinmaydi ({@link #isAcceptedForNew}); hisobotlarda TERMINAL kanaliga tushadi.
     */
    BANK("Bank o'tkazmasi", "🏦", CashBucket.NON_CASH, false),
    CASH_AND_CARD("Naqd + Karta", "💵💳", CashBucket.SPLIT, false),
    /**
     * V96: bitta to'lov ikki usulda — naqd qism kassaning naqd chelagiga, terminal qism plastik chelakka va TERMINAL
     * kanaliga. Qismlar {@code cashPart} + {@code cardPart} (= terminal qism) ustunlarida; ikkalasi ham {@code > 0}.
     */
    CASH_AND_TERMINAL("Naqd + terminal", "💵🖥️", CashBucket.SPLIT, false),
    OTHER("Boshqa", "❓", CashBucket.NON_CASH, false);

    /** Summa kassaning qaysi balansiga tushishi. */
    public enum CashBucket {
        /** To'liq naqd balansga. */
        CASH,
        /** To'liq plastik (naqdsiz) balansga. */
        NON_CASH,
        /** Ikkiga bo'linadi: cashPart -> naqd, cardPart -> plastik. */
        SPLIT
    }

    /** Eski nom -> yangi qiymat. Bazada va eski so'rovlarda hali uchraydi. */
    private static final Map<String, PaymentMethod> LEGACY_ALIASES = Map.of(
        "PLASTIC", CARD,
        "ONLINE", OTHER,
        "BANK_TRANSFER", BANK
    );

    private final String label;
    private final String icon;
    private final CashBucket cashBucket;
    private final boolean online;

    PaymentMethod(String label, String icon, CashBucket cashBucket, boolean online) {
        this.label = label;
        this.icon = icon;
        this.cashBucket = cashBucket;
        this.online = online;
    }

    public String getLabel() {
        return label;
    }

    public String getIcon() {
        return icon;
    }

    public CashBucket getCashBucket() {
        return cashBucket;
    }

    /** Onlayn to'lov tizimimi? Kassada "onlayn qabul qilish" yoqilgan bo'lishi shart. */
    public boolean isOnline() {
        return online;
    }

    /** Ikki qismga bo'linadigan usulmi (CASH_AND_CARD, CASH_AND_TERMINAL). */
    public boolean isSplit() {
        return cashBucket == CashBucket.SPLIT;
    }

    /**
     * SPLIT usulining naqdsiz qismi ({@code cardPart}) qaysi aniq usulga tushadi: CASH_AND_CARD — CARD,
     * CASH_AND_TERMINAL — TERMINAL; boshqa usullarda null.
     */
    public PaymentMethod splitNonCashMethod() {
        return switch (this) {
            case CASH_AND_CARD -> CARD;
            case CASH_AND_TERMINAL -> TERMINAL;
            default -> null;
        };
    }

    /** Qismlarning ikkalasi ham musbat bo'lishi shartmi (CASH_AND_TERMINAL; eski CASH_AND_CARD da 0 qism ruxsat). */
    public boolean requiresPositiveParts() {
        return this == CASH_AND_TERMINAL;
    }

    /** Yangi to'lov / xarajat / kassa yozuvida ishlatsa bo'ladimi (BANK — yo'q, buyurtmachi qarori 2026-10-05). */
    public boolean isAcceptedForNew() {
        return this != BANK;
    }

    /** Matnni qiymatga o'giradi; tanilmasa null. Eski nomlarni ham tushunadi. */
    public static PaymentMethod parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim().toUpperCase(Locale.ROOT).replace(' ', '_');
        PaymentMethod alias = LEGACY_ALIASES.get(key);
        if (alias != null) {
            return alias;
        }
        try {
            return valueOf(key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Matnni qiymatga o'giradi; tanilmasa berilgan qiymatni qaytaradi. */
    public static PaymentMethod parseOrDefault(String raw, PaymentMethod fallback) {
        PaymentMethod parsed = parseOrNull(raw);
        return parsed != null ? parsed : fallback;
    }
}
