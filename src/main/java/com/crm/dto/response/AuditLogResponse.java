package com.crm.dto.response;

import lombok.*;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditLogResponse {
    private Long id;
    private LocalDateTime createdAt;
    private Long userId;
    private String username;
    private String userRole;
    private String action;
    private String entityType;
    private Long entityId;
    private String entityLabel;
    private String summary;
    /** Parse qilingan detailsJson — {"changes":[...]}. Bo'sh bo'lsa null. */
    private Object details;
    private String ipAddress;

    // ── V99 ──────────────────────────────────────────────────────────────
    /** ANNOTATION | HTTP (eski yozuv — ANNOTATION). */
    private String source;
    /** Saqlangan modul, eski yozuvda obyekt turidan ({@code com.crm.audit.AuditModules}). */
    private String module;
    private String httpMethod;
    private String path;
    private Integer statusCode;
    /** Eski yozuv — true. */
    private Boolean success;
    private Long durationMs;
    /** Parse qilingan request_summary (niqoblangan). */
    private Object request;
    private String userAgent;
}
