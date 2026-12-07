package com.crm.entity;

import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.PaymentStatus;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "payments")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @UuidGenerator
    @Column(unique = true, nullable = false, updatable = false)
    private UUID uuid;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "student_id", nullable = false)
    private Student student;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "group_id")
    private Group group;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "student_group_id")
    private StudentGroup studentGroup;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cash_register_id")
    private CashRegister cashRegister;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "payment_date", nullable = false)
    private LocalDate paymentDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method")
    @Builder.Default
    private PaymentMethod paymentMethod = PaymentMethod.CASH;

    @Enumerated(EnumType.STRING)
    @Builder.Default
    private PaymentStatus status = PaymentStatus.PAID;

    /** To'lov davri boshi (DB: period_from). */
    @Column(name = "period_from")
    private LocalDate periodStart;

    /** To'lov davri oxiri (DB: period_to). */
    @Column(name = "period_to")
    private LocalDate periodEnd;

    @Column(length = 500)
    private String description;

    @Column(name = "discount_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Column(name = "bonus_discount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal bonusDiscount = BigDecimal.ZERO;

    @Column(name = "receipt_number", length = 32, unique = true)
    private String receiptNumber;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "received_by")
    private User receivedBy;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "balance_used", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal balanceUsed = BigDecimal.ZERO;

    /** amount - discountAmount. To'lov sifatida hisoblangan summa (balans + naqd). */
    @Column(name = "payable_amount", precision = 12, scale = 2)
    private BigDecimal payableAmount;

    /** Kassaga tushgan real pul: payableAmount - balanceUsed. */
    @Column(name = "cash_amount", precision = 12, scale = 2)
    private BigDecimal cashAmount;

    /**
     * V96: "Naqd + terminal" (kassaga CASH_AND_TERMINAL bilan tushgan) to'lovning naqd qismi. Boshqa to'lovlarda null.
     * {@code ck_payments_split_parts}: ikkalasi null YOKI ikkalasi {@code > 0} va yig'indisi = {@code cashAmount}.
     */
    @Column(name = "split_cash_part", precision = 12, scale = 2)
    private BigDecimal splitCashPart;

    /** V96: "Naqd + terminal" to'lovning terminal qismi. Boshqa to'lovlarda null. */
    @Column(name = "split_terminal_part", precision = 12, scale = 2)
    private BigDecimal splitTerminalPart;

    /**
     * {@code Idempotency-Key} sarlavhasi (§7.3). UNIQUE, NULL ruxsat — eski front
     * kalitsiz ham ishlaydi (himoyasiz).
     */
    @Column(name = "idempotency_key", length = 64, unique = true)
    private String idempotencyKey;

    /** So'rov tanasining barmoq izi — bir xil kalit, boshqa body → 409. */
    @Column(name = "idempotency_hash", length = 64)
    private String idempotencyHash;

    /** Kassa kirimi ({@code cash_transactions.id}) — I5. */
    @Column(name = "cash_transaction_id")
    private Long cashTransactionId;

    // ── Bekor qilish (§6.4) ──
    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by_id")
    private User cancelledBy;

    @Column(name = "cancel_reason", length = 500)
    private String cancelReason;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** API compatibility alias. */
    @Transient
    public LocalDate getPeriodFrom() {
        return periodStart;
    }

    public void setPeriodFrom(LocalDate periodFrom) {
        this.periodStart = periodFrom;
    }

    /** API compatibility alias. */
    @Transient
    public LocalDate getPeriodTo() {
        return periodEnd;
    }

    public void setPeriodTo(LocalDate periodTo) {
        this.periodEnd = periodTo;
    }

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (paymentDate == null) {
            paymentDate = LocalDate.now();
        }
        if (discountAmount == null) {
            discountAmount = BigDecimal.ZERO;
        }
        if (bonusDiscount == null) {
            bonusDiscount = BigDecimal.ZERO;
        }
        if (balanceUsed == null) {
            balanceUsed = BigDecimal.ZERO;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
