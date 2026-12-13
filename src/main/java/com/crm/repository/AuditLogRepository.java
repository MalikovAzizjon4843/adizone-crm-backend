package com.crm.repository;

import com.crm.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface AuditLogRepository
        extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    List<AuditLog> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, Long entityId);

    /**
     * Bitta obyektning bitta turdagi amallari — lid lentasida mas'ul
     * almashuvini olish uchun. Filtr aynan uchta ustun bo'yicha, ya'ni
     * boshqa maydon tahrirlari lentaga tushmaydi.
     */
    List<AuditLog> findByEntityTypeAndEntityIdAndActionOrderByCreatedAtDesc(
        String entityType, Long entityId, String action);

    /** Lid lentasi: lid vazifalarining audit yozuvlari (muddat ko'chirilishi — TASK_RESCHEDULED). */
    List<AuditLog> findByEntityTypeAndEntityIdIn(String entityType, Collection<Long> entityIds);

    @Query("SELECT DISTINCT a.action FROM AuditLog a ORDER BY a.action")
    List<String> findDistinctActions();

    @Query("SELECT DISTINCT a.entityType FROM AuditLog a WHERE a.entityType IS NOT NULL ORDER BY a.entityType")
    List<String> findDistinctEntityTypes();

    @Modifying
    @Query("DELETE FROM AuditLog a WHERE a.createdAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);

    /**
     * Moliyaviy BO'LMAGAN ANNOTATION yozuvlari (amal ham, obyekt turi ham ro'yxatda emas). entityType NULL — oddiy.
     * HTTP manbali yozuvlarga tegmaydi — ular {@link #deleteHttpOlderThan} bo'yicha.
     */
    @Modifying
    @Query("""
        DELETE FROM AuditLog a
        WHERE a.createdAt < :cutoff
          AND (a.source IS NULL OR a.source <> 'HTTP')
          AND a.action NOT IN :financialActions
          AND (a.entityType IS NULL OR a.entityType NOT IN :financialTypes)
        """)
    int deleteRegularOlderThan(@Param("cutoff") LocalDateTime cutoff,
                               @Param("financialActions") Collection<String> financialActions,
                               @Param("financialTypes") Collection<String> financialTypes);

    /** Moliyaviy ANNOTATION yozuvlari (amal YOKI obyekt turi ro'yxatda). HTTP manbalilarga tegmaydi. */
    @Modifying
    @Query("""
        DELETE FROM AuditLog a
        WHERE a.createdAt < :cutoff
          AND (a.source IS NULL OR a.source <> 'HTTP')
          AND (a.action IN :financialActions OR a.entityType IN :financialTypes)
        """)
    int deleteFinancialOlderThan(@Param("cutoff") LocalDateTime cutoff,
                                 @Param("financialActions") Collection<String> financialActions,
                                 @Param("financialTypes") Collection<String> financialTypes);

    /** V99: faqat HTTP manbali yozuvlar ({@code app.audit.http-retention-days}). ANNOTATION — hech qachon. */
    @Modifying
    @Query(value = "DELETE FROM AuditLog a WHERE a.source = 'HTTP' AND a.createdAt < :cutoff")
    int deleteHttpOlderThan(@Param(value = "cutoff") LocalDateTime cutoff);

    // ── Facets (GET /api/audit/facets) ───────────────────────────────────────────────────

    @Query(value = """
        SELECT a.module, a.entityType, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.module, a.entityType
        """)
    List<Object[]> countByModuleAndEntityType(@Param(value = "from") LocalDateTime from,
                                              @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.action, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.action ORDER BY COUNT(a) DESC
        """)
    List<Object[]> countByAction(@Param(value = "from") LocalDateTime from,
                                 @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.userId, a.username, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.userId, a.username ORDER BY COUNT(a) DESC
        """)
    List<Object[]> countByUser(@Param(value = "from") LocalDateTime from,
                               @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.userRole, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.userRole ORDER BY COUNT(a) DESC
        """)
    List<Object[]> countByRole(@Param(value = "from") LocalDateTime from,
                               @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.source, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.source
        """)
    List<Object[]> countBySource(@Param(value = "from") LocalDateTime from,
                                 @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.httpMethod, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to AND a.httpMethod IS NOT NULL
        GROUP BY a.httpMethod ORDER BY COUNT(a) DESC
        """)
    List<Object[]> countByHttpMethod(@Param(value = "from") LocalDateTime from,
                                     @Param(value = "to") LocalDateTime to);

    @Query(value = """
        SELECT a.success, COUNT(a) FROM AuditLog a
        WHERE a.createdAt >= :from AND a.createdAt <= :to
        GROUP BY a.success
        """)
    List<Object[]> countBySuccess(@Param(value = "from") LocalDateTime from,
                                  @Param(value = "to") LocalDateTime to);
}
