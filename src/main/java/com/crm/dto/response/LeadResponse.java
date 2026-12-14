package com.crm.dto.response;

import com.crm.entity.enums.LeadTaskState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LeadResponse {
    private Long id;
    private UUID uuid;
    private String fullName;
    private String phone;
    private String parentPhone;
    private String address;
    private String course;
    private String format;
    /** Bosqich kodi ({@code lead_stages.code}). */
    private String status;
    /** Joriy tildagi nomi — {@code lead_stages} dan. */
    private String statusLabel;
    /** Bosqich toifasi (V95): ACTIVE | WON | LOST | OTHER. */
    private com.crm.entity.enums.StageCategory stageCategory;
    private String source;
    /** Kutilayotgan to'lov summasi. Bosqich talab qilmasa null. */
    private BigDecimal amount;

    private String notes;
    private Boolean converted;
    private Long studentId;
    private String studentName;
    private Long assignedUserId;
    private String assignedUserName;
    private LocalDateTime assignedAt;
    private long commentsCount;
    private String lastCommentText;

    /**
     * Eng yaqin OCHIQ vazifa. Saqlanmaydi — har so'rovda batch so'rov bilan
     * yuklanadi (qarang {@code TaskService.loadNextOpenTasks}).
     */
    private LocalDateTime nextTaskDueAt;
    private String nextTaskTitle;
    /** Kanban kartasidagi rangli nuqta: NONE/PLANNED/TODAY/OVERDUE. */
    private LeadTaskState taskState;
    /** Lidning ochiq vazifalari soni (batch — {@code TaskService.loadOpenTaskCounts}). */
    private long openTaskCount;
    /**
     * Vazifa majburiyligi buzilgan (V79): bosqich {@code requires_task} (faqat OPEN turi)
     * va ochiq vazifa yo'q. Eski lidlarda ham true bo'lishi mumkin — qoida retroaktiv
     * bloklamaydi, faqat ko'rsatadi.
     */
    private boolean taskMissing;

    /** Joriy rad etish sababi (V95) — faqat REJECTED bosqichida. */
    private Long rejectReasonId;
    private String rejectReasonName;
    private String rejectComment;
    /** Birinchi rad etilish vaqti (write-once, director dashboard). */
    private LocalDateTime rejectedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // ── Meta reklama atributsiyasi (V98) — Meta bo'lmagan lidda hammasi null ──
    private String metaAdId;
    private String metaAdName;
    private String metaAdsetId;
    private String metaAdsetName;
    private String metaCampaignId;
    private String metaCampaignName;
    /** {@code fb} / {@code ig} / ... */
    private String metaPlatform;
    private Boolean metaIsOrganic;
    /** FULL | IDS_ONLY | NOT_FOUND | ERROR; null — urinilmagan. */
    private String metaAttributionStatus;

    // ── V101 ──
    /** Lid voronkasi — bosqichidan aniqlanadi ({@code lead_stages.pipeline_id}). */
    private Long pipelineId;
    private String pipelineCode;
    /** Sayt UTM atributsiyasi — boshqa kanallarda null. */
    private String utmSource;
    private String utmMedium;
    private String utmCampaign;
    private String utmContent;
    private String utmTerm;
    private String clickId;
    private String landingUrl;
    private String referrer;
    private LocalDateTime firstSeenAt;
}
