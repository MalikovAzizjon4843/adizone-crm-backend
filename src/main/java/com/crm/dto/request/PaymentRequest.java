package com.crm.dto.request;

import com.crm.entity.enums.PaymentMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class PaymentRequest {
    @NotNull(message = "{payment.studentId.required}")
    private Long studentId;
    private Long groupId;
    @NotNull(message = "{payment.amount.required}")
    @DecimalMin(value = "0.0", message = "{payment.amount.min}")
    private BigDecimal amount;
    private PaymentMethod paymentMethod = PaymentMethod.CASH;
    private LocalDate paymentDate;
    private LocalDate periodFrom;
    private LocalDate periodTo;
    private String description;
    private String notes;
    private BigDecimal discountAmount;
    /** Cash register that receives this payment as income. */
    private Long cashRegisterId;
    /** Kassaga yoziladigan usulni majburan belgilaydi (PaymentMethod nomi).
     *  Ko'rsatilmasa — paymentMethod ishlatiladi. Eski "PLASTIC" -> CARD. */
    private String paymentMethodForCash;
    /** Faqat SPLIT usullarda (CASH_AND_CARD, CASH_AND_TERMINAL): kassaga tushadigan summaning naqd qismi. */
    private BigDecimal cashPart;
    /** Faqat CASH_AND_CARD uchun: kassaga tushadigan summaning karta qismi. */
    private BigDecimal cardPart;
    /**
     * Faqat CASH_AND_TERMINAL ("Naqd + terminal", V96): kassaga tushadigan summaning terminal qismi.
     * {@code cashPart + terminalPart} = kassaga tushadigan summa, ikkalasi ham {@code > 0}.
     * Yuborilmasa {@code cardPart} terminal qismi sifatida olinadi.
     */
    private BigDecimal terminalPart;
    /** O'quvchi balansidan foydalanilsinmi. null/false — balans ishlatilmaydi. */
    private Boolean useBalance;
    /**
     * Frontend hisoblagan balans summasi — FAQAT ma'lumot uchun saqlanadi,
     * hisobda ISHLATILMAYDI. Haqiqiy qiymatni backend o'zi hisoblaydi.
     */
    private BigDecimal balanceAmount;
    /** Apply pending student bonus/penalty on create. Defaults to true when null. */
    private Boolean applyBonuses;

    /**
     * Billing v2 (§13 #10): {@code discountAmount > 0} bo'lsa sabab majburiy
     * (yuborilmasa {@code notes} ishlatiladi). Chegirma — faqat SUPER_ADMIN, ADMIN.
     */
    private String discountReason;

    /** Preview qaytargan {@code planHash}: hisob o'zgargan bo'lsa 409 {@code payment.plan.changed}. */
    private String expectedPlanHash;
}
