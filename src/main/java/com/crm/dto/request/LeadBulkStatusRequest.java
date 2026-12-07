package com.crm.dto.request;

import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code POST /api/leads/bulk-status}: {@code leadIds} — 1–200 ta (takrorlari bitta sanaladi), {@code status} —
 * faol bosqich kodi. Rad etish bosqichida {@code rejectReasonId} majburiy (V95), sabab {@code requiresComment}
 * bo'lsa {@code rejectComment} ham. {@code amount} — summa talab qiladigan bosqich uchun (hamma lidga bir xil).
 */
@Data
public class LeadBulkStatusRequest {
    private List<Long> leadIds;
    private String status;
    private BigDecimal amount;
    private Long rejectReasonId;
    private String rejectComment;
}
