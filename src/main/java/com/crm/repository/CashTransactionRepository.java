package com.crm.repository;

import com.crm.entity.CashTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

@Repository
public interface CashTransactionRepository extends JpaRepository<CashTransaction, Long>,
        JpaSpecificationExecutor<CashTransaction> {

    long countByCashRegister_Id(Long cashRegisterId);

    /** Billing v2 dan oldingi to'lov kirimi — chek raqami izohi bo'yicha (bekor qilish uchun). */
    java.util.Optional<CashTransaction> findFirstByCashRegister_IdAndTypeAndNote(
        Long cashRegisterId, com.crm.entity.enums.CashTransactionType type, String note);

    List<CashTransaction> findByPaymentId(Long paymentId);

    /** Yozuv teskarisi (REVERSAL) bormi — qo'lda yozuv ikki marta bekor qilinmasin. */
    boolean existsByRelatedTxIdAndType(Long relatedTxId, com.crm.entity.enums.CashTransactionType type);

    /** Ro'yxat sahifasi uchun: qaysi yozuvlar teskari yozilgan (bitta so'rov). */
    List<CashTransaction> findByRelatedTxIdInAndType(java.util.Collection<Long> relatedTxIds,
                                                     com.crm.entity.enums.CashTransactionType type);

    @Query("SELECT c FROM CashTransaction c WHERE c.teacher.id = :teacherId AND c.cashRegister.id = :cashRegisterId AND c.type = com.crm.entity.enums.CashTransactionType.EXPENSE AND c.note LIKE :notePattern")
    List<CashTransaction> findPayrollTransactions(
        @Param("teacherId") Long teacherId,
        @Param("cashRegisterId") Long cashRegisterId,
        @Param("notePattern") String notePattern
    );

    /**
     * Imtihon to'lovlari (leaves-exams-contracts §4.2): kirim − teskari yozuvlar, sana oralig'ida.
     * Moliya hisobotida alohida qator {@code examFees}.
     */
    @Query("""
        SELECT COALESCE(SUM(CASE WHEN t.type = com.crm.entity.enums.CashTransactionType.INCOME THEN t.amount
                                 WHEN t.type = com.crm.entity.enums.CashTransactionType.REVERSAL THEN -t.amount
                                 ELSE 0 END), 0)
        FROM CashTransaction t
        WHERE t.examRegistrationId IS NOT NULL AND t.transactionDate BETWEEN :from AND :to
        """)
    java.math.BigDecimal sumExamFees(@Param("from") java.time.LocalDate from, @Param("to") java.time.LocalDate to);

    /** Kunlik topshirish (V86): kassaning hali topshirilmagan, bajarilgan yozuvlari, eskisi avval. */
    @Query(value = """
        SELECT t FROM CashTransaction t
        WHERE t.cashRegister.id = :registerId AND t.handoverId IS NULL
          AND t.status = com.crm.entity.enums.CashTransactionStatus.COMPLETED
        ORDER BY t.id
        """)
    List<CashTransaction> findUnhanded(@Param(value = "registerId") Long registerId);

    /** Topshirishga bog'lash: {@code maxId} gacha (preview bilan bir xil to'plam), qulf ostida. */
    @Modifying
    @Query(value = """
        UPDATE CashTransaction t SET t.handoverId = :handoverId
        WHERE t.cashRegister.id = :registerId AND t.handoverId IS NULL AND t.id <= :maxId
          AND t.status = com.crm.entity.enums.CashTransactionStatus.COMPLETED
        """)
    int stampHandover(@Param(value = "handoverId") Long handoverId,
                      @Param(value = "registerId") Long registerId,
                      @Param(value = "maxId") Long maxId);

    /** Rad etilgan topshirish: yozuvlar bo'shatiladi (keyingi topshirishga tushadi). */
    @Modifying
    @Query(value = "UPDATE CashTransaction t SET t.handoverId = NULL WHERE t.handoverId = :handoverId")
    int releaseHandover(@Param(value = "handoverId") Long handoverId);
}
