package com.crm.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * Universal audit izi: kim, qachon, nima qildi.
 *
 * <p>username / userRole / entityLabel — ataylab SNAPSHOT (FK emas).
 * Foydalanuvchi o'chirilsa yoki ismi o'zgarsa ham log o'zgarmasin;
 * o'chirilgan obyektning nomi ham log ichida qolishi kerak.
 */
@Entity
@Table(name = "audit_logs", indexes = {
    @Index(name = "idx_audit_created", columnList = "created_at DESC"),
    @Index(name = "idx_audit_user", columnList = "user_id"),
    @Index(name = "idx_audit_entity", columnList = "entity_type, entity_id"),
    @Index(name = "idx_audit_action", columnList = "action"),
    @Index(name = "idx_audit_module", columnList = "module"),
    @Index(name = "idx_audit_success", columnList = "success"),
    @Index(name = "idx_audit_source", columnList = "source")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** Tizim amallarida null. */
    @Column(name = "user_id")
    private Long userId;

    @Column(length = 100)
    private String username;

    @Column(name = "user_role", length = 30)
    private String userRole;

    /** CREATE / UPDATE / DELETE / LOGIN / LOGIN_FAILED / EXPORT / IMPORT / PAYMENT / REPAIR */
    @Column(nullable = false, length = 30)
    private String action;

    @Column(name = "entity_type", length = 50)
    private String entityType;

    @Column(name = "entity_id")
    private Long entityId;

    /** O'qish uchun nom — obyekt o'chsa ham qoladi. */
    @Column(name = "entity_label", length = 255)
    private String entityLabel;

    @Column(length = 500)
    private String summary;

    /** {"changes":[{"field":..,"old":..,"new":..}]} */
    @Column(name = "details_json", columnDefinition = "TEXT")
    private String detailsJson;

    @Column(name = "ip_address", length = 45)
    private String ipAddress;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    // ── V99: umumiy HTTP audit qatlami (HttpAuditFilter) ─────────────────────────────────

    /**
     * {@code ANNOTATION} ({@code @Audited} servis amali) yoki {@code HTTP} (faqat so'rov qatlami yozgan).
     * V99 dan oldingi yozuvlarda NULL — ANNOTATION deb hisoblanadi ({@link com.crm.audit.AuditSource}).
     */
    @Column(name = "source", length = 20)
    private String source;

    /** students, payments, cash, ... — {@link com.crm.audit.AuditModules}. Eski yozuvlarda NULL. */
    @Column(name = "module", length = 40)
    private String module;

    @Column(name = "http_method", length = 10)
    private String httpMethod;

    /** Yo'l shabloni, query'siz: {@code /api/students/{id}/groups/{enrollmentId}}. */
    @Column(name = "path", length = 255)
    private String path;

    @Column(name = "status_code")
    private Integer statusCode;

    /** Eski (V99 dan oldingi) yozuvlarda NULL — ular faqat commit bo'lgan amallar edi (true deb hisoblanadi). */
    @Column(name = "success")
    private Boolean success;

    @Column(name = "duration_ms")
    private Long durationMs;

    /** So'rov qisqa mazmuni (JSON, ≤ 2 KB, maxfiy maydonlar niqoblangan) — {@link com.crm.audit.RequestSummaries}. */
    @Column(name = "request_summary", columnDefinition = "TEXT")
    private String requestSummary;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
