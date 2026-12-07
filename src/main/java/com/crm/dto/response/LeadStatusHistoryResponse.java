package com.crm.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LeadStatusHistoryResponse {
    private Long id;
    private String fromStatus;
    private String fromStatusLabel;
    private String toStatus;
    private String toStatusLabel;
    private Long changedById;
    private String changedByName;
    private LocalDateTime changedAt;
    private String note;
    /** REJECTED ga o'tishdagi sabab (V95); boshqa o'tishlarda null. Nofaol sabab ham nomi bilan ko'rinadi. */
    private Long rejectReasonId;
    private String rejectReasonName;
    private String rejectComment;
    /** Oldingi bosqichda necha kun turgani. Birinchi yozuvda null. */
    private Long daysInPreviousStatus;
}
