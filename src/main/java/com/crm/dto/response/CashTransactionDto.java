package com.crm.dto.response;

import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.CashDirection;
import com.crm.entity.enums.CashTransactionStatus;
import com.crm.entity.enums.CashTransactionType;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
public class CashTransactionDto {
    private Long id;
    private String uuid;
    private Long cashRegisterId;
    private CashTransactionType type;
    private PaymentMethod paymentMethod;
    private Long studentId;
    private String studentName;
    private Long teacherId;
    private String teacherName;
    private String transactionName;
    private BigDecimal amount;
    /** IN — kassaga kirdi, OUT — chiqdi ({@link com.crm.entity.enums.CashDirection}). */
    private CashDirection direction;
    /** IN → +amount, OUT → −amount. */
    private BigDecimal signedAmount;
    /** O'"'"'quvchi to'"'"'lovi (kirim va uning REVERSAL i). */
    private Long paymentId;
    /** Oylik to'"'"'lovi (chiqim va uning REVERSAL i). */
    private Long payrollId;
    /** Imtihon to'lovi (kirim va uning REVERSAL i). */
    private Long examRegistrationId;
    /** REVERSAL → asl yozuv; TRANSFER kirim qatori → chiqim qatori. */
    private Long relatedTxId;
    /** Faqat SPLIT usullarda (CASH_AND_CARD, CASH_AND_TERMINAL) to'ldiriladi: naqd qism. */
    private BigDecimal cashPart;
    /** Faqat CASH_AND_CARD: karta qismi. */
    private BigDecimal cardPart;
    /** Faqat CASH_AND_TERMINAL (V96): terminal qismi (bazada {@code card_part} ustunida). */
    private BigDecimal terminalPart;
    /**
     * Summa to'lov usuli guruhlari bo'yicha ({@link com.crm.entity.enums.PaymentChannel}):
     * odatda bitta kalit; CASH_AND_CARD — {@code {CASH: cashPart, CARD: cardPart}},
     * CASH_AND_TERMINAL — {@code {CASH: cashPart, TERMINAL: terminalPart}}.
     */
    private java.util.Map<String, BigDecimal> channelAmounts;
    private String note;
    private CashTransactionStatus status;
    private LocalDate periodMonth;
    private BigDecimal totalAmount;
    private LocalDate transactionDate;
    private LocalDateTime createdAt;
    private String createdByName;
    /** Kassa kategoriyasi kodi (V86; TRANSFER — null). */
    private String category;
    /** Kunlik topshirish (null — hali topshirilmagan). */
    private Long handoverId;
    /** Kitob sotuvi (V87). */
    private Long bookSaleId;
    /** Yetkazib beruvchiga to'lov (V87). */
    private Long bookSupplierPaymentId;
    /** Qo'lda kiritilgan yozuv (V104): kirim / chiqim / o'tkazma formasi. Avtomatik yozuvda false. */
    private boolean manualEntry;
    /**
     * Yozuv bekor qilingan bo'lsa — uning teskarisi (REVERSAL) id si; aks holda null. Faqat ro'yxatda
     * ({@code GET /{id}/transactions}) va {@code POST /transactions/{id}/void} javobida to'ldiriladi.
     */
    private Long reversedByTxId;
    /**
     * SA "Bekor qilish" tugmasini ko'rsatsin: qo'lda kiritilgan, bekor qilinmagan kirim yoki chiqim
     * ({@code POST /api/cash-registers/transactions/{id}/void}). O'tkazma va avtomatik yozuvlarda false.
     */
    private boolean voidable;
}
