package com.crm.dto.response;

import com.crm.entity.enums.LeadTaskState;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.TaskType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskResponse {
    private Long id;
    private UUID uuid;
    private String title;
    private String description;
    private TaskType type;
    private String typeLabel;
    private TaskStatus status;
    private String statusLabel;
    private LocalDateTime dueAt;
    private Boolean allDay;
    /** Kartadagi rang: NONE/PLANNED/TODAY/OVERDUE. Yopilgan vazifada NONE. */
    private LeadTaskState state;
    private Long assignedToId;
    private String assignedToName;
    private Long createdById;
    private String createdByName;
    private Long leadId;
    private String leadName;
    /**
     * V102: lid voronkasi kodi (masalan {@code SALES}, {@code HR}) — lid bosqichidan (noma'lum eski bosqich — default
     * voronka); lidsiz vazifa — null.
     */
    private String leadPipelineCode;
    private Long studentId;
    private String studentName;
    private LocalDateTime completedAt;
    private Long completedById;
    private String completedByName;
    private String result;
    /** Tizim yaratgan vazifa (V80) — lid mas'uli almashsa ochiq bo'lsa yangi mas'ulga o'tadi. */
    private Boolean autoCreated;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
