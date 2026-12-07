package com.crm.entity.enums;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Kassa hisobotlaridagi to'lov usuli guruhi: balans va tranzaksiyalar shu kesimda alohida.
 * {@link PaymentMethod} → kanal: CLICK/PAYME/UZUM → ONLINE, BANK → TERMINAL (buyurtmachi qarori 2026-10-05:
 * bank to'lovi = terminal; BANK kanali yo'q), qolganlari o'z nomi bilan.
 *
 * <p>SPLIT usullar ikkiga bo'linadi — {@code cashPart → CASH}, {@code cardPart →} usulning naqdsiz kanali:
 * {@link PaymentMethod#CASH_AND_CARD} — CARD, {@link PaymentMethod#CASH_AND_TERMINAL} — TERMINAL (V96)
 * ({@code CashRegisterService.bucketAmounts} bilan aynan bir xil: naqd qism — naqd chelak, qolgani — plastik).
 * Qismlari saqlanmagan eski SPLIT yozuvi va usuli yo'q yozuv to'liq CASH ga — saqlangan
 * {@code cash_balance} ham shunday yozilgan.
 *
 * <p>Bazada saqlanmaydi: har doim {@code payment_method} + {@code cash_part/card_part} dan hisoblanadi.
 */
public enum PaymentChannel {

    CASH("Naqd"),
    CARD("Karta"),
    TERMINAL("Terminal"),
    ONLINE("Onlayn (Click, Payme, Uzum)"),
    OTHER("Boshqa");

    private final String label;

    PaymentChannel(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    /** Naqd kassa chelagi ({@code cash_balance}); qolgan hammasi — {@code plastic_balance}. */
    public boolean isCash() {
        return this == CASH;
    }

    /** Bo'linmaydigan usul kanali; SPLIT usullar uchun {@link #split} ishlatiladi (qismsiz eski yozuv — CASH). */
    public static PaymentChannel of(PaymentMethod method) {
        if (method == null) {
            return CASH;
        }
        return switch (method) {
            case CASH, CASH_AND_CARD, CASH_AND_TERMINAL -> CASH;
            case CARD -> CARD;
            case TERMINAL, BANK -> TERMINAL;   // BANK — eski yozuvlar (V78 dan oldin): bank to'lovi = terminal
            case CLICK, PAYME, UZUM -> ONLINE;
            case OTHER -> OTHER;
        };
    }

    /** Bitta yozuv summasining kanallar bo'yicha taqsimoti (musbat qiymatlar). */
    public static Map<PaymentChannel, BigDecimal> split(PaymentMethod method, BigDecimal amount,
                                                        BigDecimal cashPart, BigDecimal cardPart) {
        Map<PaymentChannel, BigDecimal> out = new EnumMap<>(PaymentChannel.class);
        BigDecimal value = amount != null ? amount : BigDecimal.ZERO;
        if (method != null && method.isSplit() && cashPart != null && cardPart != null) {
            if (cashPart.signum() != 0) {
                out.put(CASH, cashPart);
            }
            if (cardPart.signum() != 0) {
                out.merge(splitNonCashChannel(method), cardPart, BigDecimal::add);
            }
            return out;
        }
        out.put(of(method), value);
        return out;
    }

    /** SPLIT usulning naqdsiz qismi kanali: CASH_AND_CARD — CARD, CASH_AND_TERMINAL — TERMINAL; boshqasi — null. */
    public static PaymentChannel splitNonCashChannel(PaymentMethod method) {
        PaymentMethod nonCash = method != null ? method.splitNonCashMethod() : null;
        return nonCash != null ? of(nonCash) : null;
    }

    /**
     * Shu kanalga tushishi mumkin bo'lgan usullar (filtr uchun); SPLIT usullar — CASH da va o'z naqdsiz kanalida
     * (CASH_AND_CARD — CARD, CASH_AND_TERMINAL — TERMINAL).
     */
    public List<PaymentMethod> methods() {
        return Arrays.stream(PaymentMethod.values())
            .filter(m -> of(m) == this || splitNonCashChannel(m) == this)
            .toList();
    }

    /** Matn → kanal; tanilmasa null. Usul nomi ham qabul qilinadi (CLICK → ONLINE); BANK — kanal emas (null). */
    public static PaymentChannel parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return valueOf(key);
        } catch (IllegalArgumentException e) {
            PaymentMethod m = PaymentMethod.parseOrNull(key);
            return m != null && !m.isSplit() && m != PaymentMethod.BANK ? of(m) : null;
        }
    }
}
