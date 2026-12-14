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
public class LeadRejectReasonResponse {
    private Long id;
    private String name;
    private Boolean requiresComment;
    private Integer sortOrder;
    private Boolean isActive;
    /** V101: null — barcha voronkalar. */
    private Long pipelineId;
    private LocalDateTime createdAt;
}
