package com.crm.repository;

import com.crm.entity.Student;
import com.crm.entity.enums.MarketingSource;
import com.crm.entity.enums.StudentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface StudentRepository extends JpaRepository<Student, Long>, JpaSpecificationExecutor<Student> {

    /** Billing v2: /api/admin/billing/refresh-snapshots. */
    @Query("SELECT s.id FROM Student s ORDER BY s.id")
    List<Long> findAllIds();

    Optional<Student> findByPhone(String phone);

    Page<Student> findByStatus(StudentStatus status, Pageable pageable);
    List<Student> findByStatus(StudentStatus status);

    long countByStatus(StudentStatus status);
    long countByMarketingSource(MarketingSource source);

    long countByBalanceLessThan(BigDecimal amount);

    @Query("SELECT COUNT(s) FROM Student s WHERE s.status = :status "
           + "AND s.updatedAt >= :from AND s.updatedAt <= :to")
    long countByStatusAndUpdatedAtBetween(
        @Param("status") StudentStatus status,
        @Param("from") LocalDateTime from,
        @Param("to") LocalDateTime to);

    @Query("SELECT s FROM Student s WHERE " +
           "LOWER(s.firstName) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(s.lastName) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "s.phone LIKE CONCAT('%', :search, '%') OR " +
           "LOWER(COALESCE(s.admissionNumber,'')) LIKE LOWER(CONCAT('%', :search, '%'))")
    Page<Student> searchStudents(@Param("search") String search, Pageable pageable);

    @Query("SELECT s FROM Student s WHERE s.status = :status AND (" +
           "LOWER(s.firstName) LIKE LOWER(CONCAT('%', :search, '%')) OR " +
           "LOWER(s.lastName) LIKE LOWER(CONCAT('%', :search, '%')))")
    Page<Student> searchByStatusAndName(@Param("status") StudentStatus status,
                                        @Param("search") String search, Pageable pageable);

    @Query("SELECT COUNT(s) FROM Student s WHERE s.createdAt >= :from AND s.createdAt <= :to")
    long countByCreatedAtBetween(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    @Query("SELECT s.marketingSource, COUNT(s) FROM Student s GROUP BY s.marketingSource")
    List<Object[]> countByMarketingSourceGrouped();

    @Query("SELECT EXTRACT(MONTH FROM s.createdAt), EXTRACT(YEAR FROM s.createdAt), COUNT(s) " +
           "FROM Student s WHERE s.createdAt >= :from " +
           "GROUP BY EXTRACT(YEAR FROM s.createdAt), EXTRACT(MONTH FROM s.createdAt) " +
           "ORDER BY EXTRACT(YEAR FROM s.createdAt), EXTRACT(MONTH FROM s.createdAt)")
    List<Object[]> getStudentGrowthByMonth(@Param("from") LocalDateTime from);

    @Query("SELECT s.gender, COUNT(s) FROM Student s WHERE s.gender IS NOT NULL GROUP BY s.gender")
    List<Object[]> countByGender();

    @Query("SELECT s.status, COUNT(s) FROM Student s GROUP BY s.status")
    List<Object[]> countByStatusGrouped();

    @Query("SELECT DISTINCT s FROM Student s JOIN s.studentGroups sg "
           + "WHERE s.status IN (com.crm.entity.enums.StudentStatus.FROZEN, com.crm.entity.enums.StudentStatus.LEFT) "
           + "AND sg.isActive = false "
           + "AND sg.balance < 0")
    List<Student> findArchivedOrFrozenWithDebt();

    List<Student> findByStatusIn(List<StudentStatus> statuses);

    @Query(value = "SELECT admission_number FROM students WHERE admission_number LIKE '0-%' "
           + "ORDER BY admission_number DESC LIMIT 1", nativeQuery = true)
    Optional<String> findLatestAutoAdmissionNumber();

    @Query("""
        SELECT DISTINCT s FROM Student s
        JOIN s.studentGroups sg
        JOIN sg.group g
        WHERE g.teacher.id = :teacherId
          AND sg.isActive = true
          AND sg.leaveDate IS NULL
        """)
    Page<Student> findDistinctActiveByTeacherId(
        @Param("teacherId") Long teacherId, Pageable pageable);

    @Query("""
        SELECT DISTINCT s FROM Student s
        JOIN s.studentGroups sg
        JOIN sg.group g
        WHERE g.teacher.id = :teacherId
          AND sg.isActive = true
          AND sg.leaveDate IS NULL
          AND s.status = :status
        """)
    Page<Student> findDistinctActiveByTeacherIdAndStatus(
        @Param("teacherId") Long teacherId,
        @Param("status") StudentStatus status,
        Pageable pageable);

    @Query("""
        SELECT DISTINCT s FROM Student s
        JOIN s.studentGroups sg
        JOIN sg.group g
        WHERE g.teacher.id = :teacherId
          AND sg.isActive = true
          AND sg.leaveDate IS NULL
          AND (
            LOWER(s.firstName) LIKE LOWER(CONCAT('%', :search, '%'))
            OR LOWER(s.lastName) LIKE LOWER(CONCAT('%', :search, '%'))
            OR s.phone LIKE CONCAT('%', :search, '%')
            OR LOWER(COALESCE(s.admissionNumber,'')) LIKE LOWER(CONCAT('%', :search, '%'))
          )
        """)
    Page<Student> searchDistinctActiveByTeacherId(
        @Param("teacherId") Long teacherId,
        @Param("search") String search,
        Pageable pageable);

    @Query("""
        SELECT CASE WHEN COUNT(s) > 0 THEN true ELSE false END
        FROM Student s
        JOIN s.studentGroups sg
        JOIN sg.group g
        WHERE s.id = :studentId
          AND g.teacher.id = :teacherId
          AND sg.isActive = true
          AND sg.leaveDate IS NULL
        """)
    boolean existsActiveInTeacherGroups(
        @Param("studentId") Long studentId,
        @Param("teacherId") Long teacherId);

    /** Mini App bog'lash (telegram-platform §3.4): telefon variantlaridan biri bilan, berilgan holatdan tashqari. */
    List<Student> findByPhoneInAndStatusNot(java.util.Collection<String> phones, StudentStatus status);

    List<Student> findByParentPhoneInAndStatusNot(java.util.Collection<String> phones, StudentStatus status);

    /** calls: formatlangan ({@code +998 90 ...}) eski yozuvlar — LIKE naqshi, chaqiruvchi kanonik shaklni tekshiradi. */
    List<Student> findByPhoneLikeAndStatusNot(String pattern, StudentStatus status);

    List<Student> findByParentPhoneLikeAndStatusNot(String pattern, StudentStatus status);

    /** Holatlar bo'yicha soni (statistika kartalari) — [status, soni]. */
    @Query(value = "SELECT s.status, COUNT(s) FROM Student s GROUP BY s.status")
    List<Object[]> countGroupedByStatus();

    /** ACTIVE va ochiq sinov yozilmasi bor (faol, muzlatilmagan, {@code is_trial}) o'quvchilar soni — "sinovda". */
    @Query(value = """
        SELECT COUNT(s) FROM Student s
        WHERE s.status = com.crm.entity.enums.StudentStatus.ACTIVE
          AND EXISTS (SELECT 1 FROM StudentGroup sg
                      WHERE sg.student = s AND sg.isTrial = true AND sg.isActive = true AND sg.frozenFrom IS NULL)
        """)
    long countActiveWithOpenTrial();

    /** Shulardan sinov muddati o'tgani: ochiq sinov yozilmasining {@code payment_start_date < today}. */
    @Query(value = """
        SELECT COUNT(s) FROM Student s
        WHERE s.status = com.crm.entity.enums.StudentStatus.ACTIVE
          AND EXISTS (SELECT 1 FROM StudentGroup sg
                      WHERE sg.student = s AND sg.isTrial = true AND sg.isActive = true AND sg.frozenFrom IS NULL
                        AND sg.paymentStartDate < :today)
        """)
    long countActiveWithOverdueTrial(@Param(value = "today") java.time.LocalDate today);
}
