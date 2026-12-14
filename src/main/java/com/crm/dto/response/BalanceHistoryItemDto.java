package com.crm.dto.response;

import com.crm.entity.enums.BalanceTransactionType;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BalanceHistoryItemDto {
    private LocalDateTime date;
    private BalanceTransactionType type;
    private String typeLabel;
    private BigDecimal amount;
    private BigDecimal balanceAfter;
    private String note;
    private Long groupId;
    private String groupName;
    private String createdBy;

    // ── Billing v2 (§10.2) ──
    private Long id;
    /** FIFO uchun sana (davr boshi, to'lov sanasi, muzlatish sanasi...). */
    private LocalDate effectiveDate;
    /** REVERSAL / qaytarim / ko'chirish jufti. */
    private Long relatedTxId;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private PeriodRef billingPeriod;
    /** PAYMENT / DISCOUNT uchun. */
    private Long paymentId;
    private String receiptNumber;

    /**
     * Davr: {@code amount} — joriy davr summasi; oxirgi davr (guruh shu davrda tugaydi) bo'lsa {@code proratedLessons}
     * va {@code lessonPrice} ("7 dars × 250 000"), to'liq davrda ikkalasi null.
     *
     * <p>{@code carried} — guruhga ko'chirishda boshqa yozilmadan o'tgan davr (V100,
     * {@code billing_periods.carried_from_period_id}); {@code carriedFromGroupName} — zanjirdagi ENG BIRINCHI manba
     * davr guruhi (A → B → C da C davri uchun A). Oddiy davrda {@code false} / null; manba davr topilmasa (o'chirilgan)
     * — topilgan eng chuqur manba guruhi, birinchi bo'g'in ham yo'q bo'lsa null.
     */
    public record PeriodRef(LocalDate start, LocalDate end, BigDecimal amount, Integer proratedLessons,
                            BigDecimal lessonPrice, boolean carried, String carriedFromGroupName) {
    }
}
