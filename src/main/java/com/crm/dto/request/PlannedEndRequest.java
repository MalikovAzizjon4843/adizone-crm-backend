package com.crm.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * {@code PATCH /api/students/{id}/groups/{enrollmentId}/planned-end} — o'qishni tugatish sanasi.
 * {@code date = null} — sana olib tashlanadi (oxirgi davr to'liq summaga qaytadi).
 */
@Data
public class PlannedEndRequest {

    /** Oxirgi o'qish kuni; null — bekor qilish. */
    private LocalDate date;

    /** Oxirgi davr summasi qo'lda (SA/ADMIN); null — darslar bo'yicha. Berilsa {@code comment} majburiy. */
    @DecimalMin(value = "0", message = "{plannedEnd.manualAmount.negative}")
    private BigDecimal manualAmount;

    @Size(max = 500, message = "{plannedEnd.comment.tooLong}")
    private String comment;
}
