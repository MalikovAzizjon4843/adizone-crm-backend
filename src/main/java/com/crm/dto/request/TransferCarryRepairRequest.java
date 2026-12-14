package com.crm.dto.request;

import lombok.Data;

import java.util.List;

/**
 * {@code POST /api/admin/repair/transfer-carried-periods}: {@code studentGroupIds} berilsa — faqat shu yozilmalar
 * (nomzod bo'lmaganlari SKIPPED bilan qaytadi), bo'sh / yo'q — barcha nomzodlar.
 */
@Data
public class TransferCarryRepairRequest {
    private List<Long> studentGroupIds;
}
