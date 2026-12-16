package com.crm.entity;

import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.CashTransactionStatus;
import com.crm.entity.enums.CashTransactionType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "cash_transactions")
@Getter
@Setter
@NoArgsConstructor
public class CashTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false, updatable = false, length = 36)
    private String uuid;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cash_register_id", nullable = false)
    private CashRegister cashRegister;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CashTransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", length = 20)
    private PaymentMethod paymentMethod;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "student_id")
    private Student student;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "teacher_id")
    private Teacher teacher;

    @Column(name = "transaction_name")
    private String transactionName;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /** Faqat SPLIT usullarda (CASH_AND_CARD, CASH_AND_TERMINAL): summaning naqd qismi. Boshqa usullarda null. */
    @Column(name = "cash_part", precision = 15, scale = 2)
    private BigDecimal cashPart;

    /**
     * Faqat SPLIT usullarda: summaning naqdsiz qismi — CASH_AND_CARD da karta, CASH_AND_TERMINAL da terminal (V96;
     * kanal usuldan aniqlanadi). Boshqa usullarda null.
     */
    @Column(name = "card_part", precision = 15, scale = 2)
    private BigDecimal cardPart;

    @Column(columnDefinition = "TEXT")
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CashTransactionStatus status = CashTransactionStatus.COMPLETED;

    @Column(name = "period_month")
    private LocalDate periodMonth;

    @Column(name = "total_amount", precision = 15, scale = 2)
    private BigDecimal totalAmount;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "target_cash_register_id")
    private CashRegister targetCashRegister;

    @Column(name = "transaction_date", nullable = false)
    private LocalDate transactionDate;

    /** Billing v2 (I5): o'quvchi to'lovi kirimi va uning REVERSAL i. */
    @Column(name = "payment_id")
    private Long paymentId;

    /** REVERSAL → asl kassa yozuvi. */
    @Column(name = "related_tx_id")
    private Long relatedTxId;

    /** Payroll v2: oylik to'lovi chiqimi va uning REVERSAL i. */
    @Column(name = "payroll_id")
    private Long payrollId;

    /** Imtihon to'lovi kirimi va uning REVERSAL i (leaves-exams-contracts §4.1). */
    @Column(name = "exam_registration_id")
    private Long examRegistrationId;

    /** Kitob sotuvi kirimi (V87, {@code book_sales.id}). */
    @Column(name = "book_sale_id")
    private Long bookSaleId;

    /** Yetkazib beruvchiga to'lov chiqimi (V87, {@code book_supplier_payments.id}). */
    @Column(name = "book_supplier_payment_id")
    private Long bookSupplierPaymentId;

    /**
     * Kassa kategoriyasi — {@code cash_categories.code} (V86). TRANSFER — null; REVERSAL — asl yozuvniki.
     * Eski yozuvlar: docs/ops/cash-category-backfill.sql.
     */
    @Column(name = "category", length = 40)
    private String category;

    /** Kunlik topshirish ({@code cash_handovers.id}); null — hali topshirilmagan (V86). */
    @Column(name = "handover_id")
    private Long handoverId;

    /**
     * Qo'lda kiritilgan kassa yozuvi (V104): {@code POST /{id}/income}, {@code /{id}/expense}, {@code /transfer}.
     * {@code false} (standart) — avtomatik (to'lov, oylik, xarajat moduli, kitob, qaytarish, topshirish, REVERSAL) yoki
     * V104 qoidasiga tushmagan eski yozuv. Faqat TRUE yozuvni SA bekor qila oladi ({@code POST /transactions/{id}/void}).
     * Bazada V104 dan keyin NOT NULL DEFAULT FALSE; eski (V104 dan oldingi) qator null bo'lishi mumkin — false kabi.
     */
    @Column(name = "manual_entry")
    private Boolean manualEntry = Boolean.FALSE;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @PrePersist
    protected void onCreate() {
        if (uuid == null) {
            uuid = UUID.randomUUID().toString();
        }
        if (status == null) {
            status = CashTransactionStatus.COMPLETED;
        }
        if (transactionDate == null) {
            transactionDate = LocalDate.now();
        }
        if (manualEntry == null) {
            manualEntry = Boolean.FALSE;
        }
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
