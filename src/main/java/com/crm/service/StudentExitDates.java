package com.crm.service;

import com.crm.billing.EnrollmentLifecycleService;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.exception.BadRequestException;
import com.crm.repository.StudentGroupRepository;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * O'quvchining "chiqqan sanasi" ({@code leftAt}) va "muzlatilgan sanasi" ({@code frozenAt}) — qoida BITTA joyda
 * ({@link StudentSince} kabi): ro'yxat javobi ({@link #of}, {@link #load}), filtr ({@link #leftBetween},
 * {@link #frozenBetween}), saralash ({@link #orderByLeftAtDesc}, {@link #orderByFrozenAtDesc}) va "Ketganlar" /
 * "Muzlatilganlar" sahifalari shu yerdan.
 *
 * <p>Yozilma ({@code student_groups}) turlari:
 * <ul>
 *   <li><b>muzlatilgan</b> — {@link EnrollmentLifecycleService#isFrozen}: {@code frozen_from} bor yoki nofaol va
 *       {@code exit_reason = 'FROZEN'};</li>
 *   <li><b>ochiq</b> — {@code is_active = true} yoki muzlatilgan (o'quvchi markazdan ketmagan);</li>
 *   <li><b>chiqilgan</b> — qolganlari: nofaol ({@code is_active} false/NULL) va muzlatilmagan (ko'chirish, sabab
 *       bilan chiqarish, muzlatilgandan keyin yakunlash ham — {@code closeFrozen}).</li>
 * </ul>
 *
 * <p><b>leftAt</b> — o'quvchida OCHIQ yozilma qolmagan bo'lsa, chiqilgan yozilmalarning eng oxirgisi
 * ({@code leave_date ?? exit_date}, bir kunda — keyin yaratilgani). Bu aynan {@code StudentStatusService.derive}
 * LEFT / GRADUATED / SUSPENDED holatini chiqaradigan yozilma. Muzlatish sanasi bu yerga KIRMAYDI. Ochiq yozilma
 * bor (faol yoki muzlatilgan) — {@code null}: o'quvchi ketmagan.
 *
 * <p><b>frozenAt</b> — hozir muzlatilgan yozilmalarning ENG KECHGI muzlatilgan kuni
 * ({@code frozen_from ?? leave_date ?? exit_date}): o'quvchi FROZEN holatiga shu kuni o'tgan (oxirgi faol guruh
 * muzlatilgan). Boshqa guruhi faol bo'lsa ham to'ldiriladi — "Muzlatilganlar" sahifasi kabi; muzlatilgan
 * yozilma yo'q — {@code null}.
 *
 * <p>SQL ko'rinishi MAX(...) bilan: oxirgi yozilmaning sanasi = sanalar maksimumi (id faqat qaysi yozilma
 * ekanini — guruh va sababni — tanlaydi, sanaga ta'sir qilmaydi). Sanasiz yozilmalar Java tartibida eng boshida,
 * SQL da MAX ularni e'tiborsiz qoldiradi — natija bir xil.
 */
public final class StudentExitDates {

    private StudentExitDates() {
    }

    /** O'quvchi bo'yicha natija: sanalar va ular olingan yozilmalar (guruh, sabab uchun). */
    public record Dates(LocalDate leftAt, StudentGroup left, LocalDate frozenAt, StudentGroup frozen) {

        public static final Dates NONE = new Dates(null, null, null, null);

        public ExitReasonCode leftReasonCode() {
            return left != null ? StudentRosterService.exitCode(left) : null;
        }
    }

    // ── Java qoidasi ─────────────────────────────────────────────────────

    public static boolean isOpen(StudentGroup sg) {
        return Boolean.TRUE.equals(sg.getIsActive()) || EnrollmentLifecycleService.isFrozen(sg);
    }

    public static LocalDate closedOn(StudentGroup sg) {
        return sg.getLeaveDate() != null ? sg.getLeaveDate() : sg.getExitDate();
    }

    public static LocalDate frozenOn(StudentGroup sg) {
        return sg.getFrozenFrom() != null ? sg.getFrozenFrom() : closedOn(sg);
    }

    /** Oxirgi chiqilgan yozilma; ochiq yozilma bo'lsa yoki chiqilgani yo'q bo'lsa — null. */
    public static StudentGroup lastLeft(Collection<StudentGroup> all) {
        if (all == null || all.stream().anyMatch(StudentExitDates::isOpen)) {
            return null;
        }
        return all.stream()
            .max(Comparator.comparing((StudentGroup sg) -> closedOn(sg), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(StudentGroup::getId, Comparator.nullsFirst(Comparator.naturalOrder())))
            .orElse(null);
    }

    /** Eng kech muzlatilgan yozilma; yo'q bo'lsa null. */
    public static StudentGroup latestFrozen(Collection<StudentGroup> all) {
        if (all == null) {
            return null;
        }
        return all.stream()
            .filter(EnrollmentLifecycleService::isFrozen)
            .max(Comparator.comparing((StudentGroup sg) -> frozenOn(sg), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(StudentGroup::getId, Comparator.nullsFirst(Comparator.naturalOrder())))
            .orElse(null);
    }

    /** O'quvchining BARCHA yozilmalari bo'yicha. */
    public static Dates of(Collection<StudentGroup> all) {
        StudentGroup left = lastLeft(all);
        StudentGroup frozen = latestFrozen(all);
        return new Dates(left != null ? closedOn(left) : null, left,
            frozen != null ? frozenOn(frozen) : null, frozen);
    }

    /** Sahifadagi o'quvchilar uchun — bitta batch so'rov (guruh bilan). Yozilmasiz o'quvchi — {@link Dates#NONE}. */
    public static Map<Long, Dates> load(StudentGroupRepository repo, Collection<Long> studentIds) {
        Map<Long, Dates> out = new HashMap<>();
        if (studentIds == null || studentIds.isEmpty()) {
            return out;
        }
        Map<Long, List<StudentGroup>> byStudent = new HashMap<>();
        for (StudentGroup sg : repo.findWithGroupByStudentIds(studentIds)) {
            byStudent.computeIfAbsent(sg.getStudent().getId(), k -> new ArrayList<>()).add(sg);
        }
        for (Long id : studentIds) {
            List<StudentGroup> all = byStudent.get(id);
            out.put(id, all != null ? of(all) : Dates.NONE);
        }
        return out;
    }

    /** {@code from <= date <= to} (ikkala chegara KIRADI); null chegara — cheklanmaydi; null sana — mos emas. */
    public static boolean within(LocalDate date, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return true;
        }
        return date != null && (from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to));
    }

    /** Teskari oraliq — 400. */
    public static void validateRange(LocalDate from, LocalDate to, String fromName, String toName) {
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestException(toName + " " + fromName + " dan oldin bo'lishi mumkin emas");
        }
    }

    // ── SQL (Criteria) ko'rinishi — yuqoridagi bilan aynan bir xil ─────────

    private static Predicate frozen(CriteriaBuilder cb, Root<StudentGroup> sg) {
        return cb.or(
            cb.isNotNull(sg.get("frozenFrom")),
            cb.and(cb.or(cb.isFalse(sg.get("isActive")), cb.isNull(sg.get("isActive"))),
                cb.equal(sg.get("exitReason"), EnrollmentLifecycleService.EXIT_FROZEN)));
    }

    private static Predicate open(CriteriaBuilder cb, Root<StudentGroup> sg) {
        return cb.or(cb.isTrue(sg.get("isActive")), frozen(cb, sg));
    }

    /** Ochiq emas — NOT(open) o'rniga ochiq yozilgan: NULL'lar bilan NOT noto'g'ri natija beradi. */
    private static Predicate left(CriteriaBuilder cb, Root<StudentGroup> sg) {
        return cb.and(
            cb.or(cb.isFalse(sg.get("isActive")), cb.isNull(sg.get("isActive"))),
            cb.isNull(sg.get("frozenFrom")),
            cb.or(cb.isNull(sg.get("exitReason")),
                cb.notEqual(sg.get("exitReason"), EnrollmentLifecycleService.EXIT_FROZEN)));
    }

    /** Builder shakli: {@code cb.coalesce(x, y)} ni Hibernate 6.3 {@code max()} argumenti sifatida tiplamaydi. */
    private static Expression<LocalDate> closedOn(CriteriaBuilder cb, Root<StudentGroup> sg) {
        CriteriaBuilder.Coalesce<LocalDate> c = cb.coalesce();
        c.value(sg.<LocalDate>get("leaveDate"));
        c.value(sg.<LocalDate>get("exitDate"));
        return c;
    }

    private static Expression<LocalDate> frozenOn(CriteriaBuilder cb, Root<StudentGroup> sg) {
        CriteriaBuilder.Coalesce<LocalDate> c = cb.coalesce();
        c.value(sg.<LocalDate>get("frozenFrom"));
        c.value(sg.<LocalDate>get("leaveDate"));
        c.value(sg.<LocalDate>get("exitDate"));
        return c;
    }

    private static Predicate hasOpen(CommonAbstractCriteria q, CriteriaBuilder cb, Root<Student> st) {
        Subquery<Long> sq = q.subquery(Long.class);
        Root<StudentGroup> sg = sq.from(StudentGroup.class);
        sq.select(sg.get("id")).where(cb.equal(sg.get("student"), st), open(cb, sg));
        return cb.exists(sq);
    }

    private static Predicate noOpen(CommonAbstractCriteria q, CriteriaBuilder cb, Root<Student> st) {
        return cb.not(hasOpen(q, cb, st));
    }

    /** {@code MAX(closedOn)} chiqilgan yozilmalar bo'yicha (ochiq yozilma sharti alohida). */
    private static Subquery<LocalDate> maxLeft(CommonAbstractCriteria q, CriteriaBuilder cb, Root<Student> st) {
        Subquery<LocalDate> sq = q.subquery(LocalDate.class);
        Root<StudentGroup> sg = sq.from(StudentGroup.class);
        sq.select(cb.greatest(closedOn(cb, sg))).where(cb.equal(sg.get("student"), st), left(cb, sg));
        return sq;
    }

    /** {@code frozenAt} — {@code MAX(frozenOn)} muzlatilgan yozilmalar bo'yicha. */
    private static Subquery<LocalDate> frozenAt(CommonAbstractCriteria q, CriteriaBuilder cb, Root<Student> st) {
        Subquery<LocalDate> sq = q.subquery(LocalDate.class);
        Root<StudentGroup> sg = sq.from(StudentGroup.class);
        sq.select(cb.greatest(frozenOn(cb, sg))).where(cb.equal(sg.get("student"), st), frozen(cb, sg));
        return sq;
    }

    /** {@code leftAt}: ochiq yozilma bor — NULL, aks holda {@link #maxLeft}. */
    private static Expression<LocalDate> leftAt(CommonAbstractCriteria q, CriteriaBuilder cb, Root<Student> st) {
        return cb.<LocalDate>selectCase()
            .when(hasOpen(q, cb, st), cb.nullLiteral(LocalDate.class))
            .otherwise(maxLeft(q, cb, st));
    }

    /**
     * {@code from <= leftAt <= to} (ikkala chegara KIRADI). Ikkalasi null — shartsiz. Har taqqoslash O'Z
     * subquery'si bilan ({@link StudentSince#between} dagi sabab).
     */
    public static Specification<Student> leftBetween(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return (root, query, cb) -> cb.conjunction();
        }
        return (root, query, cb) -> {
            List<Predicate> and = new ArrayList<>();
            and.add(noOpen(query, cb, root));
            if (from != null) {
                and.add(cb.greaterThanOrEqualTo(maxLeft(query, cb, root), from));
            }
            if (to != null) {
                and.add(cb.lessThanOrEqualTo(maxLeft(query, cb, root), to));
            }
            return cb.and(and.toArray(new Predicate[0]));
        };
    }

    /** {@code from <= frozenAt <= to} (ikkala chegara KIRADI). Ikkalasi null — shartsiz. */
    public static Specification<Student> frozenBetween(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return (root, query, cb) -> cb.conjunction();
        }
        return (root, query, cb) -> {
            List<Predicate> and = new ArrayList<>();
            if (from != null) {
                and.add(cb.greaterThanOrEqualTo(frozenAt(query, cb, root), from));
            }
            if (to != null) {
                and.add(cb.lessThanOrEqualTo(frozenAt(query, cb, root), to));
            }
            return cb.and(and.toArray(new Predicate[0]));
        };
    }

    /** Saralash: {@code leftAt DESC NULLS LAST, createdAt DESC, id DESC}. Count so'rovida qo'llanmaydi. */
    public static Specification<Student> orderByLeftAtDesc() {
        return (root, query, cb) -> {
            if (!isCountQuery(query.getResultType())) {
                query.orderBy(descNullsLast(cb, leftAt(query, cb, root)),
                    cb.desc(root.get("createdAt")), cb.desc(root.get("id")));
            }
            return cb.conjunction();
        };
    }

    /** Saralash: {@code frozenAt DESC NULLS LAST, createdAt DESC, id DESC}. Count so'rovida qo'llanmaydi. */
    public static Specification<Student> orderByFrozenAtDesc() {
        return (root, query, cb) -> {
            if (!isCountQuery(query.getResultType())) {
                query.orderBy(descNullsLast(cb, frozenAt(query, cb, root)),
                    cb.desc(root.get("createdAt")), cb.desc(root.get("id")));
            }
            return cb.conjunction();
        };
    }

    private static boolean isCountQuery(Class<?> resultType) {
        return resultType == Long.class || resultType == long.class;
    }

    private static Order descNullsLast(CriteriaBuilder cb, Expression<LocalDate> expr) {
        if (cb instanceof HibernateCriteriaBuilder hcb) {
            return hcb.desc(expr, false);
        }
        return cb.desc(expr);
    }
}
