package com.crm.service;

import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * "O'quvchi bo'lgan sana" ({@code studentSince}) — qoida BITTA joyda.
 *
 * <p>Har yozilma ({@code student_groups}) uchun "to'lovli bo'lgan kun":
 * <ul>
 *   <li>hozir sinovda ({@code is_trial = true}) — hisobga kirmaydi;</li>
 *   <li>sinovdan o'tgan ({@code trial_converted_at} bor) — {@code trial_converted_at};</li>
 *   <li>aks holda (to'g'ridan-to'g'ri to'lovli yozilma) — {@code join_date}.</li>
 * </ul>
 * {@code studentSince} = shu kunlarning ENG ERTASI (yopilgan / chiqib ketgan yozilmalar ham — tarix); bunday
 * yozilma yo'q bo'lsa — {@code students.created_at} sanasi.
 *
 * <p>Ustun YO'Q (saqlanmaydi): yozilma yaratiladigan / sinov o'tadigan joylar ko'p (billing, transfer, import) —
 * denormalizatsiya eskirib qolardi. O'rniga bog'langan subquery ({@code student_groups} da {@code student_id} bilan
 * boshlanuvchi UNIQUE indeks bor). Qoida {@link #paidFrom(CriteriaBuilder, Root)} da — filtr ham
 * ({@link #between}), javobdagi qiymat ham ({@link #load}) shu ifodadan.
 *
 * <p>Ma'lum cheklov: {@code trial_converted_at} V53 dan (director dashboard) oldin sinovdan o'tgan yozilmalarda bo'sh —
 * ularda {@code join_date} (sinov boshlangan kun) olinadi. Tekshirish: {@code docs/ops/student-since-preview.sql}.
 */
public final class StudentSince {

    private StudentSince() {
    }

    /** Bitta yozilmaning "to'lovli bo'lgan kuni" — sinovda bo'lsa NULL. */
    static Expression<LocalDate> paidFrom(CriteriaBuilder cb, Root<StudentGroup> sg) {
        return cb.<LocalDate>selectCase()
            .when(cb.isTrue(sg.get("isTrial")), cb.nullLiteral(LocalDate.class))
            .when(cb.isNotNull(sg.get("trialConvertedAt")), sg.<LocalDate>get("trialConvertedAt"))
            .otherwise(sg.<LocalDate>get("joinDate"));
    }

    /** {@code MIN(paidFrom)} — o'quvchining birinchi to'lovli yozilmasi (yo'q bo'lsa NULL). */
    private static Subquery<LocalDate> firstPaid(CommonAbstractCriteria query, CriteriaBuilder cb, Root<Student> student) {
        Subquery<LocalDate> sq = query.subquery(LocalDate.class);
        Root<StudentGroup> sg = sq.from(StudentGroup.class);
        sq.select(cb.least(paidFrom(cb, sg))).where(cb.equal(sg.get("student"), student));
        return sq;
    }

    /**
     * {@code from <= studentSince <= to} (ikkala chegara ham KIRADI, ixtiyoriy). Ikkalasi null — shartsiz.
     *
     * <p>{@code COALESCE(MIN(...), created_at::date)} o'rniga ikki tarmoq: to'lovli yozilmasi bor — MIN bo'yicha;
     * yo'q — {@code created_at} (vaqt) bo'yicha. Sana/vaqt cast'i dialektga bog'liq bo'lmasin (H2 testlari va PG).
     */
    public static Specification<Student> between(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return (root, query, cb) -> cb.conjunction();
        }
        return (root, query, cb) -> {
            List<Predicate> paid = new ArrayList<>();
            List<Predicate> created = new ArrayList<>();
            if (from != null) {
                paid.add(cb.greaterThanOrEqualTo(firstPaid(query, cb, root), from));
                created.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from.atStartOfDay()));
            }
            if (to != null) {
                paid.add(cb.lessThanOrEqualTo(firstPaid(query, cb, root), to));
                created.add(cb.lessThan(root.get("createdAt"), to.plusDays(1).atStartOfDay()));
            }
            // Har tarmoq O'Z subquery'si bilan: bitta predikatni cb.not() bilan qayta ishlatish xavfli
            // (Hibernate 6 da negatsiya o'sha obyektga ta'sir qilishi mumkin — ikkala tarmoq buzilardi).
            paid.add(cb.isNotNull(firstPaid(query, cb, root)));
            created.add(cb.isNull(firstPaid(query, cb, root)));
            return cb.or(cb.and(paid.toArray(new Predicate[0])), cb.and(created.toArray(new Predicate[0])));
        };
    }

    /** Sahifadagi o'quvchilar uchun {@code studentId -> studentSince} — bitta GROUP BY so'rov. */
    public static Map<Long, LocalDate> load(EntityManager em, Collection<Student> students) {
        Map<Long, LocalDate> out = new HashMap<>();
        if (students.isEmpty()) {
            return out;
        }
        List<Long> ids = students.stream().map(Student::getId).toList();
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<StudentGroup> sg = cq.from(StudentGroup.class);
        cq.multiselect(sg.get("student").get("id"), cb.least(paidFrom(cb, sg)))
            .where(sg.get("student").get("id").in(ids))
            .groupBy(sg.get("student").get("id"));
        for (Object[] row : em.createQuery(cq).getResultList()) {
            if (row[1] != null) {
                out.put(((Number) row[0]).longValue(), (LocalDate) row[1]);
            }
        }
        for (Student s : students) {
            out.computeIfAbsent(s.getId(), id -> fallback(s.getCreatedAt()));
        }
        return out;
    }

    private static LocalDate fallback(LocalDateTime createdAt) {
        return createdAt != null ? createdAt.toLocalDate() : null;
    }
}
