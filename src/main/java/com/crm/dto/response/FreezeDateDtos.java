package com.crm.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Muzlatish sanasini o'zgartirish: {@code POST /api/students/{id}/freeze-date/preview} va {@code PATCH …/freeze-date}. */
public final class FreezeDateDtos {

    private FreezeDateDtos() {
    }

    /**
     * Bitta davr qaytarimi.
     *
     * @param carried   guruhga ko'chirishda boshqa yozilmadan o'tgan davr (V100)
     * @param oldRefund eski sana bilan yozilgan muzlatish qaytarimi (bekor qilinadi — REVERSAL)
     * @param newRefund yangi sana bilan qaytarim (PERIOD_REFUND)
     * @param diff      {@code newRefund − oldRefund} (musbat — balansga qo'shiladi)
     */
    public record Line(Long periodId, LocalDate start, LocalDate end, BigDecimal amount, boolean carried,
                       BigDecimal oldRefund, BigDecimal newRefund, BigDecimal diff) {
    }

    /**
     * @param applied {@code false} — preview (hech narsa yozilmagan)
     */
    public record Result(boolean applied, Long studentId, Long studentGroupId, Long groupId, String groupName,
                         String paymentType, LocalDate oldFrozenFrom, LocalDate newFrozenFrom, List<Line> periods,
                         BigDecimal oldRefundTotal, BigDecimal newRefundTotal, BigDecimal refundDiff,
                         BigDecimal balanceBefore, BigDecimal balanceAfter, BigDecimal debtAfter, String statusAfter) {
    }
}
