package com.crm.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Ko'chirilgan davr ta'miri (V100): {@code GET /api/admin/repair/transfer-carried-periods} (dryRun hisobot) va
 * {@code POST …/transfer-carried-periods?dryRun=}.
 */
public final class TransferCarryDtos {

    private TransferCarryDtos() {
    }

    /**
     * Bitta yozilma.
     *
     * @param state            {@code FROZEN} / {@code ACTIVE} / {@code CLOSED} (yopilgan — {@code exitReasonCode} da sabab)
     * @param edgeKind         ko'chirish qanday topildi: {@code LEDGER} (TRANSFER_OUT/IN juftligi), {@code LINK}
     *                         ({@code enrollment_transfer_links}), {@code SIGNATURE} (balans 0 bo'lib ledger izi yo'q:
     *                         "Boshqa guruhga o'tdi" bilan yopilgan yozilma + ±7 kunda yangi yozilma, langar = manba davr
     *                         oxiri + 1)
     * @param transferDate     ko'chirish kuni (manba yozilma chiqqan kun)
     * @param transferInTxId   yangi yozilmadagi TRANSFER_IN (yo'q bo'lsa null) — ko'chirilgan davrning {@code carried_tx_id}
     * @param sourcePeriodId   ko'chiriladigan davr (zanjirda — eng boshidagi yozilma davri)
     * @param chainDepth       0 — bevosita manba; 1+ — oraliq yozilmalar orqali (A → B → C)
     * @param action           {@code CARRY} (faqat davr), {@code CARRY_FREEZE_REFUND} (muzlatish qaytarimi ham),
     *                         {@code CARRY_RECALC} (tugash sanasi davr ichida — oxirgi davr qayta hisobi)
     * @param expectedRefund   yoziladigan (dryRun) / yozilgan qaytarim
     * @param balanceBefore    yozilma balansi (ledger) oldin; {@code balanceAfter} — keyin
     * @param status           {@code APPLIED} (dryRun da — qo'llanadi), {@code SKIPPED}, {@code FAILED}
     * @param reasonCode       SKIPPED / FAILED sababi: {@code REPAIRED}, {@code NOT_AFFECTED}, {@code BILLING_HOLD},
     *                         {@code START_TAKEN}, {@code ERROR}
     * @param carriedPeriodId  yozilgan ko'chirilgan davr (dryRun da rollback qilingan id)
     */
    public record Row(Long studentGroupId, Long studentId, String admissionNumber, String studentName, Long groupId,
                      String groupName, String state, LocalDate joinDate, LocalDate paymentStartDate, LocalDate frozenFrom,
                      LocalDate leaveDate, String exitReasonCode, String edgeKind, Long sourceStudentGroupId,
                      String sourceGroupName, LocalDate transferDate, Long transferInTxId, BigDecimal transferInAmount,
                      LocalDate transferInDate, Long sourcePeriodId, LocalDate periodStart, LocalDate periodEnd,
                      BigDecimal periodAmount, BigDecimal periodRefunded, int chainDepth, String action,
                      BigDecimal expectedRefund, BigDecimal balanceBefore, BigDecimal balanceAfter, String status,
                      String reasonCode, String reason, Long carriedPeriodId) {
    }

    public record Report(boolean dryRun, int candidates, int applied, int skipped, int failed, BigDecimal totalRefund,
                         List<Row> rows) {
    }
}
