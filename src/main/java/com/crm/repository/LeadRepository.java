package com.crm.repository;

import com.crm.entity.Lead;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface LeadRepository extends JpaRepository<Lead, Long>, JpaSpecificationExecutor<Lead> {

    Optional<Lead> findByPhone(String phone);

    /**
     * Barcha telefonlar — import oldidan dublikatlarni aniqlash uchun.
     * Lidlar soni minglab, faqat bitta ustun: xotiraga sig'adi va
     * har qator uchun alohida so'rovdan ancha arzon.
     */
    @Query("SELECT l.phone FROM Lead l WHERE l.phone IS NOT NULL")
    List<String> findAllPhones();

    Optional<Lead> findByMetaLeadgenId(String metaLeadgenId);

    /**
     * Reklama atributsiyasi backfill nomzodlari (V98): {@code meta_leadgen_id} bor lidlar. {@code all = false} —
     * faqat to'liq bo'lmaganlar (status NULL / IDS_ONLY / ERROR); NOT_FOUND va FULL qayta so'ralmaydi.
     *
     * <p>Tartib: hali URINILMAGANLAR ({@code meta_attributed_at IS NULL}) birinchi, keyin eng eski urinish, keyin
     * id. Avval {@code ORDER BY id} edi — IDS_ONLY / ERROR bo'lib qolganlar nomzodligicha qolgani uchun keyingi
     * chaqiruv yana o'sha birinchi partiyani olardi va qolganlariga hech qachon yetib bormasdi.
     */
    @Query(value = """
        SELECT l.id FROM Lead l
        WHERE l.metaLeadgenId IS NOT NULL
          AND (:all = true OR l.metaAttributionStatus IS NULL
               OR l.metaAttributionStatus NOT IN ('FULL', 'NOT_FOUND'))
        ORDER BY l.metaAttributedAt ASC NULLS FIRST, l.id ASC
        """)
    List<Long> findMetaAttributionCandidates(
        @Param(value = "all") boolean all,
        org.springframework.data.domain.Pageable pageable);

    /** Backfill {@code remaining}: nomzod sharti ({@link #findMetaAttributionCandidates}) + hali urinilmagan. */
    @Query(value = """
        SELECT COUNT(l) FROM Lead l
        WHERE l.metaLeadgenId IS NOT NULL
          AND l.metaAttributedAt IS NULL
          AND (:all = true OR l.metaAttributionStatus IS NULL
               OR l.metaAttributionStatus NOT IN ('FULL', 'NOT_FOUND'))
        """)
    long countMetaAttributionNotAttempted(@Param(value = "all") boolean all);

    /**
     * Shu telefon bilan yaqinda kelgan OCHIQ lidlar — Meta takroriy
     * murojaatini aniqlash uchun.
     *
     * <p>Yopilgan lid ataylab hisobga olinmaydi: yarim yil oldin rad etilgan
     * odam qaytib murojaat qilsa, bu yangi lid va yangi ish.
     *
     * <p>{@code closedStatuses} — {@code LeadStageService.closedCodes()}.
     * Ro'yxat bo'sh bo'lishi mumkin emas (CONVERTED va REJECTED doim bor),
     * shuning uchun {@code IN} xavfsiz.
     */
    @Query("""
        SELECT l FROM Lead l
        WHERE l.phone = :phone
          AND l.createdAt >= :since
          AND l.status NOT IN :closedStatuses
        ORDER BY l.createdAt DESC
        """)
    List<Lead> findRecentOpenByPhone(
        @Param("phone") String phone,
        @Param("since") LocalDateTime since,
        @Param("closedStatuses") java.util.Collection<String> closedStatuses);

    long countByImportBatch(String importBatch);

    List<Lead> findByImportBatch(String importBatch);

    /** Bosqich kodi bo'yicha — {@code lead_stages.code}. */
    long countByStatus(String status);

    /**
     * Bir nechta bosqich bo'yicha. Konvert bosqichlari ikkita bo'lgani uchun
     * ("online o'quvchi" va "offline o'quvchi") konvertatsiya hisoblari
     * bitta kod emas, to'plam bilan ishlaydi.
     */
    long countByStatusIn(java.util.Collection<String> statuses);

    @Query("SELECT COUNT(l) FROM Lead l WHERE l.createdAt >= :from AND l.createdAt <= :to")
    long countByCreatedAtBetween(
        @Param("from") LocalDateTime from,
        @Param("to") LocalDateTime to);

    /**
     * Davrda yaratilgan lidlar, {@code excluded} bosqichlaridan tashqari (V101: sotuvga kirmaydigan voronkalar —
     * {@code LeadStageService.nonSalesCodes()}). Bo'sh to'plam o'rniga sentinel ({@code "__NONE__"}) bering.
     */
    @Query("SELECT COUNT(l) FROM Lead l WHERE l.createdAt >= :from AND l.createdAt <= :to AND l.status NOT IN :excluded")
    long countByCreatedAtBetweenExcluding(
        @Param("from") LocalDateTime from,
        @Param("to") LocalDateTime to,
        @Param("excluded") java.util.Collection<String> excluded);

    long countByConvertedTrue();

    long countByAssignedUserIsNull();

    @Query("SELECT l.status, COUNT(l) FROM Lead l GROUP BY l.status")
    List<Object[]> countByStatusGrouped();

    /**
     * Kanban sarlavhalari: bosqich, lidlar soni, shulardan biriktirilmaganlari.
     *
     * <p>Uchinchi va beshinchi ustun shu yerda ataylab: "Неразобранное"
     * hisoblagichi va uning summasi alohida so'rovsiz, qatorlar bo'yicha
     * yig'iladi. Ya'ni butun kanban bitta GROUP BY bilan qoplanadi.
     *
     * <p>{@code COALESCE} kerak: summasi yo'q lid yig'indiga 0 qo'shadi,
     * butun ustunni null qilib yubormaydi.
     */
    @Query("""
        SELECT l.status,
               COUNT(l),
               SUM(CASE WHEN l.assignedUser IS NULL THEN 1 ELSE 0 END),
               COALESCE(SUM(COALESCE(l.amount, 0)), 0),
               COALESCE(SUM(CASE WHEN l.assignedUser IS NULL
                                 THEN COALESCE(l.amount, 0) ELSE 0 END), 0)
        FROM Lead l
        GROUP BY l.status
        """)
    List<Object[]> countKanbanGrouped();

    /**
     * {@link #countKanbanGrouped} ning bitta operator uchun varianti.
     * Uchinchi ustun bu yerda doim 0 — operatorda biriktirilmagan lid
     * bo'lishi mumkin emas, lekin shakl bir xil qolsin.
     */
    @Query("""
        SELECT l.status,
               COUNT(l),
               SUM(CASE WHEN l.assignedUser IS NULL THEN 1 ELSE 0 END),
               COALESCE(SUM(COALESCE(l.amount, 0)), 0),
               COALESCE(SUM(CASE WHEN l.assignedUser IS NULL
                                 THEN COALESCE(l.amount, 0) ELSE 0 END), 0)
        FROM Lead l
        WHERE l.assignedUser.id = :userId
        GROUP BY l.status
        """)
    List<Object[]> countKanbanGroupedByUser(@Param("userId") Long userId);

    @Query("SELECT l.source, COUNT(l) FROM Lead l GROUP BY l.source")
    List<Object[]> countBySourceGrouped();

    @Query("""
        SELECT l.assignedUser.id,
               CONCAT(l.assignedUser.firstName, ' ', l.assignedUser.lastName),
               COUNT(l),
               SUM(CASE WHEN l.status IN :convertedCodes THEN 1 ELSE 0 END)
        FROM Lead l
        WHERE l.assignedUser IS NOT NULL
        GROUP BY l.assignedUser.id, l.assignedUser.firstName, l.assignedUser.lastName
        ORDER BY COUNT(l) DESC
        """)
    List<Object[]> countByOperatorGrouped(
        @Param("convertedCodes") java.util.Collection<String> convertedCodes);

    /** Batch: userId, assignedCount, convertedCount */
    @Query("""
        SELECT l.assignedUser.id,
               COUNT(l),
               SUM(CASE WHEN l.status IN :convertedCodes
                          OR l.converted = true THEN 1 ELSE 0 END)
        FROM Lead l
        WHERE l.assignedUser IS NOT NULL
          AND COALESCE(l.assignedAt, l.createdAt) >= :from
          AND COALESCE(l.assignedAt, l.createdAt) < :toExclusive
          AND l.status NOT IN :excluded
        GROUP BY l.assignedUser.id
        """)
    List<Object[]> countAssignedAndConvertedGroupedByUser(
        @Param("from") java.time.LocalDateTime from,
        @Param("toExclusive") java.time.LocalDateTime toExclusive,
        @Param("convertedCodes") java.util.Collection<String> convertedCodes,
        @Param("excluded") java.util.Collection<String> excluded);

    @Query("""
        SELECT COUNT(l) FROM Lead l
        WHERE l.assignedUser.id = :userId
          AND (l.status IN :convertedCodes OR l.converted = true)
          AND COALESCE(l.assignedAt, l.createdAt) >= :from
          AND COALESCE(l.assignedAt, l.createdAt) < :toExclusive
          AND l.status NOT IN :excluded
        """)
    long countConvertedByUserInRange(
        @Param("userId") Long userId,
        @Param("from") java.time.LocalDateTime from,
        @Param("toExclusive") java.time.LocalDateTime toExclusive,
        @Param("convertedCodes") java.util.Collection<String> convertedCodes,
        @Param("excluded") java.util.Collection<String> excluded);

    /**
     * Ochiq vazifasi yo'q, yopilmagan lidlar soni — amoCRM'dagi "Без задач".
     * Bu eng muhim ko'rsatkich: lid tizimda turgan, lekin uni oldinga
     * suradigan hech qanday rejalashtirilgan qadam yo'q.
     *
     * <p>{@code closedStatuses} — {@code LeadStageService.closedCodes()}.
     */
    @Query("""
        SELECT COUNT(l) FROM Lead l
        WHERE l.status NOT IN :closedStatuses
          AND NOT EXISTS (
            SELECT 1 FROM Task t
            WHERE t.lead = l
              AND t.status = com.crm.entity.enums.TaskStatus.OPEN)
        """)
    long countOpenLeadsWithoutTask(
        @Param("closedStatuses") java.util.Collection<String> closedStatuses);

    /**
     * Berilgan bosqichlardagi, OCHIQ vazifasi yo'q lidlar id lari — vazifasiz lidlarni bir martalik
     * tuzatish uchun ({@code POST /api/admin/repair/leads-missing-tasks}).
     */
    @Query("""
        SELECT l.id FROM Lead l
        WHERE l.status IN :statuses
          AND NOT EXISTS (
            SELECT 1 FROM Task t
            WHERE t.lead = l
              AND t.status = com.crm.entity.enums.TaskStatus.OPEN)
        ORDER BY l.id
        """)
    List<Long> findIdsWithoutOpenTaskInStatuses(
        @Param("statuses") java.util.Collection<String> statuses);

    /** {@link #countOpenLeadsWithoutTask} ning bitta operator uchun varianti. */
    @Query("""
        SELECT COUNT(l) FROM Lead l
        WHERE l.status NOT IN :closedStatuses
          AND l.assignedUser.id = :userId
          AND NOT EXISTS (
            SELECT 1 FROM Task t
            WHERE t.lead = l
              AND t.status = com.crm.entity.enums.TaskStatus.OPEN)
        """)
    long countOpenLeadsWithoutTaskByUser(
        @Param("closedStatuses") java.util.Collection<String> closedStatuses,
        @Param("userId") Long userId);

    /**
     * Bosqichdagi lidlar soni — o'chirishga ruxsat berishdan oldin.
     *
     * <p>Native so'rov: {@code LeadStage} va {@code Lead} orasida JPA
     * bog'lanishi yo'q — bog'lovchi faqat matn ({@code code}).
     */
    @Query(value = "SELECT COUNT(*) FROM leads WHERE status = :code", nativeQuery = true)
    long countByStatusCode(@Param("code") String code);

    @Modifying
    @Query(value = "UPDATE leads SET status = :newStatus WHERE status = :oldStatus", nativeQuery = true)
    int migrateStatus(@Param("oldStatus") String oldStatus, @Param("newStatus") String newStatus);

    @Modifying
    @Query(value = """
        UPDATE leads SET status = 'CONVERTED'
        WHERE status = 'ENROLLED' AND converted = true
        """, nativeQuery = true)
    int migrateEnrolledConverted();

    @Modifying
    @Query(value = """
        UPDATE leads SET status = 'ONLINE_ENROLLED'
        WHERE status = 'ENROLLED'
          AND (converted IS NULL OR converted = false)
          AND UPPER(COALESCE(format, 'OFFLINE')) = 'ONLINE'
        """, nativeQuery = true)
    int migrateEnrolledOnline();

    @Modifying
    @Query(value = """
        UPDATE leads SET status = 'OFFLINE_ENROLLED'
        WHERE status = 'ENROLLED'
          AND (converted IS NULL OR converted = false)
          AND UPPER(COALESCE(format, 'OFFLINE')) != 'ONLINE'
        """, nativeQuery = true)
    int migrateEnrolledOffline();

    /** Ommaviy biriktirish: [leadId, joriy mas'ul id (null — yo'q)]; ro'yxatda yo'q id — lid topilmadi. */
    @Query(value = "SELECT l.id, u.id FROM Lead l LEFT JOIN l.assignedUser u WHERE l.id IN :ids")
    List<Object[]> findAssigneeIdsByIds(@Param(value = "ids") java.util.Collection<Long> ids);

    /** Telefon variantlari bo'yicha (calls: kontakt moslashuvi) — yangilari oldin. */
    List<Lead> findByPhoneInOrderByCreatedAtDescIdDesc(java.util.Collection<String> phones);

    /**
     * calls: 17.09.2026 dan oldin formatlangan holda saqlangan telefonlar ({@code +998 90 045 55 17}) — LIKE naqshi
     * ({@code %9%0%...%7%}), chaqiruvchi kanonik shaklni tekshiradi. Yangilari oldin.
     */
    List<Lead> findByPhoneLikeOrderByCreatedAtDescIdDesc(String pattern);
}
