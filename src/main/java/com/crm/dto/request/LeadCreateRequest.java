package com.crm.dto.request;

import com.crm.config.PhoneDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Xodim tomonidan lid yaratish ({@code POST /api/leads}).
 *
 * <p>{@link LeadRequest} dan ataylab MEROS OLMAYDI va uni kengaytirmaydi:
 * o'sha DTO {@code /api/leads/public} da, ya'ni autentifikatsiyasiz
 * endpointda ishlatiladi. {@code status} yoki {@code assignedUserId} ni
 * o'sha shaklga qo'shish anonim chaqiruvchiga bosqich tanlash va operator
 * biriktirish imkonini berardi. Ikki kontrakt — ikki sinf.
 */
@Data
public class LeadCreateRequest {

    @NotBlank(message = "{lead.fullName.required}")
    private String fullName;

    @NotBlank(message = "{lead.phone.required}")
    @JsonDeserialize(using = PhoneDeserializer.class)
    private String phone;

    @JsonDeserialize(using = PhoneDeserializer.class)
    private String parentPhone;

    private String address;
    private String course;
    private String format;
    private String source;
    private String notes;

    /** Berilmasa — {@code pipelineId} voronkasining birinchi bosqichi (u ham berilmasa — NEW). */
    private String status;

    /**
     * Voronka (V101) — {@code status} berilmaganda lid shu voronkaning birinchi bosqichiga tushadi. {@code status}
     * bilan birga berilsa — bosqich shu voronkada bo'lishi shart (400 {@code lead.pipeline.stageMismatch}).
     */
    private Long pipelineId;

    /** {@code status} rad etish bosqichi bo'lsa MAJBURIY (V95) — {@link LeadStatusRequest#getRejectReasonId}. */
    private Long rejectReasonId;

    /** Rad etish izohi — sabab {@code requiresComment} bo'lsa majburiy. */
    private String rejectComment;

    /**
     * Operator. Berilmasa: SALES_MANAGER o'ziga oladi, ADMIN/SUPER_ADMIN da
     * null qoladi (lid "Biriktirilmagan" ustuniga tushadi).
     */
    private Long assignedUserId;
}
