package com.crm.dto.response;

import com.crm.entity.enums.PaymentMethod;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * V96: bo'lingan to'lovning bitta qismi — chekda alohida qator ("Naqd 400 000", "Terminal 300 000", keyin jami).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentPartDto {
    /** Aniq usul: CASH yoki TERMINAL. */
    private PaymentMethod method;
    /** UI nomi ("Naqd", "Terminal"). */
    private String label;
    private BigDecimal amount;
}
