package com.crm.service;

import com.crm.audit.AuditContext;
import com.crm.billing.Money;
import com.crm.dto.response.FreezeStudentResponse;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.StudentStatus;
import com.crm.repository.BalanceTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * O'quvchi yozilmasi ({@code student_groups}) amallarining audit tafsiloti — {@code @Audited} metod ICHIDAN
 * chaqiriladi va {@link AuditContext} ga yozadi: {@code changes} (maydon, eski → yangi), obyekt nomi
 * ({@code entityLabel} = "F.I.Sh. — guruh"), {@code entityId} = O'QUVCHI id (Balance kabi) va dinamik xulosa.
 *
 * <p>Ilgari bu amallar faqat statik xulosa bilan yozilardi ("O'quvchi guruhdan chiqarildi"), {@code StudentGroup}
 * yozuvlarida {@code entityId} guruh id si edi — admin panelda "Guruhdagi o'quvchi #3" (3 — guruh) ko'rinardi.
 * Mavjud yozuvlar o'zgarmaydi; bu faqat yangi yozuvlarga.
 *
 * <p>Maydon nomlari admin panel formatlashiga mos: pul — {@code *Amount} / {@code balance}, sana — {@code *Date} /
 * ISO sana. Ma'lumot uchun maydon (o'zgarmagan, masalan guruh nomi) — {@code eski = null → yangi}.
 */
@Component
@RequiredArgsConstructor
public class EnrollmentAudit {

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final BalanceTransactionRepository balanceTransactionRepository;

    /** Muzlatishdan oldingi holat ({@link #captureFrozen}) — amal entity'ni o'zgartirishidan OLDIN olinadi. */
    public record FrozenState(Long studentGroupId, String groupName, LocalDate frozenFrom, ExitReasonCode reasonCode,
                              String notes, LocalDate paymentStartDate, BigDecimal balance) {
    }

    /** To'lov sanasi o'zgarishidan oldingi qiymatlar. */
    public record AnchorState(Long studentGroupId, LocalDate paymentStartDate, Boolean isTrial) {
    }

    // ── Amallar ──────────────────────────────────────────────────────────

    /** {@code POST /api/students/{id}/freeze}. */
    public void freeze(Student student, StudentStatus statusBefore, FreezeStudentResponse r,
                       String reason, String note) {
        String group = r.getGroups() != null && !r.getGroups().isEmpty() ? r.getGroups().get(0).getGroupName() : null;
        start(student, group);
        AuditContext.summary("O'quvchi muzlatildi: " + nz(group) + ", " + dmy(r.getFreezeDate()));
        info("studentGroupId", r.getStudentGroupId());
        info("group", group);
        info("freezeDate", r.getFreezeDate());
        info("reason", blankToNull(reason));
        info("note", blankToNull(note));
        info("refundAmount", Money.normalize(r.getRefundTotal()));
        balance(r.getBalanceBefore(), r.getBalanceAfter());
        if (r.getDebtAfter() != null && r.getDebtAfter().signum() > 0) {
            info("debt", r.getDebtAfter());
        }
        status(statusBefore, student.getStatus());
    }

    /** {@code PATCH /api/students/{id}/freeze-date}: muzlatish sanasi eski → yangi, qaytarim farqi, balans. */
    public void freezeDateChange(Student student, com.crm.dto.response.FreezeDateDtos.Result r, String note) {
        start(student, r.groupName());
        AuditContext.summary("Muzlatish sanasi o'zgartirildi: " + nz(r.groupName()) + ", " + dmy(r.oldFrozenFrom())
            + " → " + dmy(r.newFrozenFrom()));
        info("studentGroupId", r.studentGroupId());
        info("group", r.groupName());
        AuditContext.change("frozenFrom", r.oldFrozenFrom(), r.newFrozenFrom());
        AuditContext.change("refundAmount", r.oldRefundTotal(), r.newRefundTotal());
        info("note", blankToNull(note));
        balance(r.balanceBefore(), r.balanceAfter());
        if (r.debtAfter() != null && r.debtAfter().signum() > 0) {
            info("debt", r.debtAfter());
        }
    }

    /** Muzlatishdan chiqarishdan OLDIN: o'sha guruhdagi muzlatilgan yozilma (yo'q bo'lsa null — amal 400 beradi). */
    public FrozenState captureFrozen(Iterable<StudentGroup> enrollments, Long groupId) {
        StudentGroup frozen = null;
        for (StudentGroup sg : enrollments) {
            if (sg.getGroup() != null && groupId != null && groupId.equals(sg.getGroup().getId())
                    && com.crm.billing.EnrollmentLifecycleService.isFrozen(sg)
                    && (frozen == null || sg.getId() > frozen.getId())) {
                frozen = sg;
            }
        }
        if (frozen == null) {
            return null;
        }
        return new FrozenState(frozen.getId(), frozen.getGroup().getGroupName(),
            StudentExitDates.frozenOn(frozen), frozen.getExitReasonCode(), frozen.getExitNotes(),
            frozen.getPaymentStartDate(), ledger(frozen.getId()));
    }

    /** {@code POST /api/students/{id}/unfreeze}. */
    public void unfreeze(Student student, StudentStatus statusBefore, FrozenState was, StudentGroup sg) {
        String group = groupName(sg);
        start(student, group);
        AuditContext.summary("O'quvchi muzlatishdan chiqarildi: " + nz(group) + ", to'lov "
            + dmy(sg.getPaymentStartDate()) + " dan");
        info("studentGroupId", sg.getId());
        info("group", group);
        if (was != null) {
            AuditContext.change("frozenFrom", was.frozenFrom(), sg.getFrozenFrom());
            AuditContext.change("freezeReason", was.reasonCode() != null ? was.reasonCode().getLabel() : null, null);
            AuditContext.change("note", blankToNull(was.notes()), blankToNull(sg.getExitNotes()));
            AuditContext.change("paymentStartDate", was.paymentStartDate(), sg.getPaymentStartDate());
            balance(was.balance(), ledger(sg.getId()));
        } else {
            info("paymentStartDate", sg.getPaymentStartDate());
            info("balance", ledger(sg.getId()));
        }
        status(statusBefore, student.getStatus());
    }

    /** Guruhdan chiqarish ({@code POST /api/groups/{g}/remove-student}, {@code DELETE /api/groups/{g}/students/{s}}). */
    public void leave(Student student, StudentStatus statusBefore, StudentGroup closed, String reason, String notes) {
        String group = groupName(closed);
        start(student, group);
        ExitReasonCode code = closed.getExitReasonCode();
        AuditContext.summary("O'quvchi guruhdan chiqarildi: " + nz(group)
            + (code != null ? " (" + code.getLabel() + ")" : ""));
        info("studentGroupId", closed.getId());
        info("group", group);
        info("exitDate", StudentExitDates.closedOn(closed));
        info("exitReasonCode", code);
        info("exitReasonLabel", code != null ? code.getLabel() : null);
        String text = blankToNull(reason);
        if (text != null && (code == null || !text.equalsIgnoreCase(code.name()))) {
            info("reason", text);
        }
        info("notes", blankToNull(notes));
        info("balance", ledger(closed.getId()));
        status(statusBefore, student.getStatus());
    }

    /** Guruhga qo'shish ({@code POST /api/groups/students}, yangi o'quvchi + guruh). */
    public void enroll(Student student, StudentStatus statusBefore, StudentGroup sg) {
        String group = groupName(sg);
        start(student, group);
        AuditContext.summary("O'quvchi guruhga qo'shildi: " + nz(group) + ", to'lov "
            + dmy(sg.getPaymentStartDate()) + " dan");
        info("studentGroupId", sg.getId());
        AuditContext.change("group", null, group);
        info("joinDate", sg.getJoinDate());
        info("paymentStartDate", sg.getPaymentStartDate());
        info("isTrial", Boolean.TRUE.equals(sg.getIsTrial()));
        info("paymentType", sg.getPaymentType());
        status(statusBefore, student.getStatus());
    }

    /** Boshqa guruhga ko'chirish ({@code POST /api/students/{id}/transfer-group}); {@code from} null — oddiy qo'shish. */
    public void transfer(Student student, StudentStatus statusBefore, StudentGroup from, LocalDate fromPaymentStart,
                         StudentGroup to, BigDecimal moved, String reason, String note) {
        String fromName = from != null ? groupName(from) : null;
        String toName = groupName(to);
        start(student, fromName != null ? fromName + " → " + toName : toName);
        AuditContext.summary("O'quvchi boshqa guruhga ko'chirildi: " + (fromName != null ? fromName + " → " : "")
            + nz(toName) + ", to'lov " + dmy(to.getPaymentStartDate()) + " dan");
        if (from != null) {
            info("fromStudentGroupId", from.getId());
        }
        info("studentGroupId", to.getId());
        AuditContext.change("group", fromName, toName);
        AuditContext.change("paymentStartDate", fromPaymentStart, to.getPaymentStartDate());
        info("joinDate", to.getJoinDate());
        if (from != null) {
            info("exitDate", StudentExitDates.closedOn(from));
            info("movedBalance", Money.normalize(Money.nz(moved)));
        }
        info("reason", blankToNull(reason));
        info("note", blankToNull(note));
        status(statusBefore, student.getStatus());
    }

    /** {@code PATCH /api/students/{id}/payment-start-date}. */
    public void reanchor(Student student, AnchorState was, StudentGroup sg) {
        String group = groupName(sg);
        start(student, group);
        AuditContext.summary("To'lov boshlanish sanasi o'zgartirildi: " + nz(group) + ", "
            + (was != null ? dmy(was.paymentStartDate()) + " → " : "") + dmy(sg.getPaymentStartDate()));
        info("studentGroupId", sg.getId());
        info("group", group);
        AuditContext.change("paymentStartDate", was != null ? was.paymentStartDate() : null, sg.getPaymentStartDate());
        if (was != null) {
            AuditContext.change("isTrial", Boolean.TRUE.equals(was.isTrial()), Boolean.TRUE.equals(sg.getIsTrial()));
        }
    }

    public static AnchorState anchorState(StudentGroup sg) {
        return new AnchorState(sg.getId(), sg.getPaymentStartDate(), sg.getIsTrial());
    }

    // ── Obyekt nomi ──────────────────────────────────────────────────────

    /** "Ali Valiyev — Guruh 5" (guruhsiz — faqat F.I.Sh.). */
    public static String label(Student student, String group) {
        String name = fullName(student);
        return group != null && !group.isBlank() ? name + " — " + group : name;
    }

    public static String fullName(Student s) {
        if (s == null) {
            return "";
        }
        return ((s.getFirstName() != null ? s.getFirstName() : "") + " "
            + (s.getLastName() != null ? s.getLastName() : "")).trim();
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private static void start(Student student, String group) {
        AuditContext.entityId(student.getId());
        AuditContext.label(label(student, group));
    }

    /** Ma'lumot satri ({@code null → qiymat}); qiymat yo'q bo'lsa yozilmaydi. */
    private static void info(String field, Object value) {
        AuditContext.change(field, null, value);
    }

    /** Balans: o'zgargan bo'lsa eski → yangi, aks holda joriy qiymat. */
    private static void balance(BigDecimal before, BigDecimal after) {
        BigDecimal b = Money.normalize(Money.nz(before));
        BigDecimal a = Money.normalize(Money.nz(after));
        if (b.compareTo(a) != 0) {
            AuditContext.change("balance", b, a);
        } else {
            info("balance", a);
        }
    }

    private static void status(StudentStatus before, StudentStatus after) {
        AuditContext.change("studentStatus", before, after);
    }

    private BigDecimal ledger(Long studentGroupId) {
        return Money.normalize(Money.nz(balanceTransactionRepository.sumAmountByStudentGroupId(studentGroupId)));
    }

    private static String groupName(StudentGroup sg) {
        return sg != null && sg.getGroup() != null ? sg.getGroup().getGroupName() : null;
    }

    private static String dmy(LocalDate d) {
        return d != null ? d.format(DMY) : "—";
    }

    private static String nz(String s) {
        return s != null ? s : "—";
    }

    private static String blankToNull(String s) {
        return s != null && !s.isBlank() ? s.trim() : null;
    }
}
