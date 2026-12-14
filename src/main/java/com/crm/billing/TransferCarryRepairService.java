package com.crm.billing;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.dto.request.TransferCarryRepairRequest;
import com.crm.dto.response.GroupEndDateDtos;
import com.crm.dto.response.ManualTransferDtos.Source;
import com.crm.dto.response.TransferCarryDtos.Report;
import com.crm.dto.response.TransferCarryDtos.Row;
import com.crm.entity.BalanceTransaction;
import com.crm.entity.BillingPeriod;
import com.crm.entity.EnrollmentTransferLink;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.enums.BalanceTransactionType;
import com.crm.entity.enums.BillingPeriodStatus;
import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.PaymentType;
import com.crm.repository.BalanceTransactionRepository;
import com.crm.repository.BillingPeriodRepository;
import com.crm.repository.EnrollmentTransferLinkRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.service.EnrollmentAudit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Eski transferlarga ko'chirilgan davr (V100) — {@code GET/POST /api/admin/repair/transfer-carried-periods} (SA).
 *
 * <p><b>Xato.</b> Guruhga ko'chirishda ({@link EnrollmentLifecycleService#transfer}) yangi yozilma langari eski davr
 * oxiridan keyin ({@code continuedAnchor}) boshlanadi, qarz/ortiqcha TRANSFER_OUT/IN bilan o'tadi, lekin joriy davr eski
 * yozilmada qolardi. Yangi yozilma muzlatilganda {@link EnrollmentLifecycleService#planFreeze} unda davr topmay
 * qaytarimni 0 qilardi (prod SG 551, SG 483); o'qishni tugatish va langar cheklovi ham shu davrni ko'rmasdi.
 *
 * <p><b>Aniqlash</b> (faqat o'qiydi). Ko'chirish qirralari (eski → yangi yozilma, ko'chirish kuni):
 * <ul>
 *   <li>LEDGER — yangi yozilmadagi TRANSFER_IN → {@code related_tx_id} → eski yozilmadagi TRANSFER_OUT;</li>
 *   <li>LINK — {@code enrollment_transfer_links} (qo'lda ko'chirish ta'miri; FROZEN_READD emas);</li>
 *   <li>SIGNATURE — balans 0 bo'lib ledger izi qolmagan transfer: eski yozilma "Boshqa guruhga o'tdi" (TRANSFERRED) bilan
 *       yopilgan, yangisi — o'sha o'quvchi, id kattaroq, {@code |join_date − chiqish| ≤ 7}, langar = manba davr oxiri + 1.</li>
 * </ul>
 * Eski yozilma TRANSFERRED bilan yopilgan bo'lishi shart (balance-transfer emas). Manba davr — eski yozilmaning ko'chirish
 * kunini qamragan, qaytarilmagan qismi bor davri; eski yozilmada davr bo'lmasa (zanjir A → B → C) — uning kiruvchi
 * qirrasi bo'yicha oldingisida (ko'pi bilan 5 qadam). Yangi yozilma nomzod: oylik, sinovsiz, o'zi keyin TRANSFERRED bilan
 * yopilmagan (oraliq emas), unda shu boshli davr yo'q (aks holda REPAIRED), o'z davri manba davr bilan kesishmaydi
 * (aks holda OWN_PERIOD_OVERLAP — qo'lda ko'rib chiqish).
 *
 * <p><b>Qo'llash</b> (har yozilma alohida tranzaksiyada, student → yozilma qulfi):
 * {@link EnrollmentLifecycleService#carryCurrentPeriod} (ledger o'zgarmaydi); yozilma muzlatilgan bo'lsa —
 * ko'chirilgan davrdan {@code frozen_from} bo'yicha muzlatish qaytarimi (PERIOD_REFUND, qarz bilan o'tgan TRANSFER_IN ga
 * bog'lanib); muzlatilmagan va tugash sanasi (guruh / o'qishni tugatish) davr ichida bo'lsa — oxirgi davr qayta hisobi
 * (faqat kamaytirish). Chiqarilgan yozilmaga qaytarim yo'q (§13 #3). Kassa va to'lovlarga tegilmaydi.
 * dryRun — aynan o'sha kod, ROLLBACK. Idempotent: ikkinchi marta nomzod qolmaydi.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransferCarryRepairService {

    static final int MAX_CHAIN = 5;
    static final int SIGNATURE_WINDOW_DAYS = ManualTransferDetectionService.WINDOW_DAYS;

    private final EnrollmentLifecycleService lifecycle;
    private final LastPeriodRecalcService recalcService;
    private final LedgerService ledger;
    private final BillingLocks locks;
    private final BillingGate gate;
    private final BillingSnapshotService snapshotService;
    private final StudentGroupRepository studentGroupRepository;
    private final BillingPeriodRepository periodRepository;
    private final BalanceTransactionRepository transactionRepository;
    private final EnrollmentTransferLinkRepository linkRepository;
    private final PlatformTransactionManager transactionManager;

    /** Ko'chirish qirrasi. */
    private record Edge(StudentGroup source, StudentGroup target, LocalDate day, BalanceTransaction transferIn,
                        String kind) {
    }

    /** Nomzod (id lar — tranzaksiyalar orasida). {@code skipReason != null} — qo'llanmaydi. */
    record Candidate(Long studentGroupId, Long studentId, Long sourceStudentGroupId, LocalDate transferDate,
                     Long transferInTxId, Long sourcePeriodId, int depth, String edgeKind, String skipReason) {
    }

    @Audited(action = AuditAction.REPAIR_TRANSFER_CARRY, entity = "StudentGroup",
        summary = "'Ko''chirilgan davrlar tiklandi: ' + #result.applied() + ' yozilma, qaytarim '"
            + " + #result.totalRefund() + ' so''m'")
    public Report repair(TransferCarryRepairRequest request, boolean dryRun) {
        if (dryRun) {
            AuditContext.skip();
        } else {
            gate.requireWritable();
        }
        Set<Long> only = request != null && request.getStudentGroupIds() != null && !request.getStudentGroupIds().isEmpty()
            ? new HashSet<>(request.getStudentGroupIds()) : null;
        List<Candidate> candidates = template(true).execute(s -> detect(only));

        List<Row> rows = new ArrayList<>();
        for (Candidate c : candidates) {
            rows.add(run(c, dryRun));
        }
        if (only != null) {
            Set<Long> seen = candidates.stream().map(Candidate::studentGroupId).collect(Collectors.toSet());
            for (Long id : only) {
                if (!seen.contains(id)) {
                    rows.add(template(true).execute(s -> notCandidate(id)));
                }
            }
        }
        int applied = (int) rows.stream().filter(r -> "APPLIED".equals(r.status())).count();
        int failed = (int) rows.stream().filter(r -> "FAILED".equals(r.status())).count();
        BigDecimal total = rows.stream().filter(r -> "APPLIED".equals(r.status()))
            .map(Row::expectedRefund).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!dryRun) {
            AuditContext.change("applied", null, applied);
            AuditContext.change("totalRefund", null, Money.normalize(total).toPlainString());
            AuditContext.change("enrollments", null, rows.stream()
                .map(r -> "sg#" + r.studentGroupId() + " " + r.status()
                    + (r.reasonCode() != null ? " (" + r.reasonCode() + ")" : "")
                    + ("APPLIED".equals(r.status()) ? " " + r.action() + " " + r.expectedRefund().toPlainString() : ""))
                .toList());
        }
        return new Report(dryRun, candidates.size(), applied, rows.size() - applied - failed, failed,
            Money.normalize(total), rows);
    }

    // ── aniqlash ────────────────────────────────────────────────────────

    List<Candidate> detect(Set<Long> only) {
        Map<Long, Edge> edges = edges();
        List<Candidate> out = new ArrayList<>();
        for (Edge e : edges.values()) {
            StudentGroup t = e.target();
            if (only != null && !only.contains(t.getId())) {
                continue;
            }
            Candidate c = candidate(e, edges, only != null);
            if (c != null) {
                out.add(c);
            }
        }
        out.sort(java.util.Comparator.comparing(Candidate::studentGroupId));
        return out;
    }

    /**
     * Nomzod yoki null (nomzod emas). {@code explicit} — aniq so'ralgan yozilma: REPAIRED / NOT_AFFECTED ham qator bo'lib
     * qaytadi.
     */
    private Candidate candidate(Edge e, Map<Long, Edge> edges, boolean explicit) {
        StudentGroup t = e.target();
        if (isTransferredExit(t) || t.getPaymentType() == PaymentType.PER_LESSON || Boolean.TRUE.equals(t.getIsTrial())) {
            return explicit ? skip(e, null, 0, "NOT_AFFECTED") : null;
        }
        Resolved r = resolve(e.source(), e.day(), edges, 0);
        if (r == null) {
            return explicit ? skip(e, null, 0, "NOT_AFFECTED") : null;
        }
        BillingPeriod p = r.period();
        List<BillingPeriod> own = periodRepository.findByStudentGroupIdOrderByPeriodStartAsc(t.getId());
        if (own.stream().anyMatch(x -> x.getPeriodStart().equals(p.getPeriodStart()))) {
            return explicit ? skip(e, p, r.depth(), "REPAIRED") : null;
        }
        boolean overlap = own.stream().anyMatch(x -> !x.carried() && x.getStatus() != BillingPeriodStatus.REFUNDED
            && !x.getPeriodStart().isAfter(p.getPeriodEnd()) && x.getPeriodEnd() != null
            && !x.getPeriodEnd().isBefore(e.day()));
        if (overlap) {
            // Transfer oqimida bo'lishi kerak emas (masalan keyin langar o'zgartirilgan) — qo'lda ko'rib chiqish
            return skip(e, p, r.depth(), "OWN_PERIOD_OVERLAP");
        }
        if (Boolean.TRUE.equals(t.getBillingHold())) {
            return skip(e, p, r.depth(), "BILLING_HOLD");
        }
        return new Candidate(t.getId(), t.getStudent().getId(), e.source().getId(), e.day(),
            e.transferIn() != null ? e.transferIn().getId() : null, p.getId(), r.depth(), e.kind(), null);
    }

    private static Candidate skip(Edge e, BillingPeriod p, int depth, String code) {
        StudentGroup t = e.target();
        return new Candidate(t.getId(), t.getStudent().getId(), e.source().getId(), e.day(),
            e.transferIn() != null ? e.transferIn().getId() : null, p != null ? p.getId() : null, depth, e.kind(), code);
    }

    private record Resolved(BillingPeriod period, int depth) {
    }

    /** {@code source} ning {@code day} ni qamragan davri; bo'lmasa — kiruvchi qirra bo'yicha oldingi yozilmada. */
    private Resolved resolve(StudentGroup source, LocalDate day, Map<Long, Edge> edges, int depth) {
        BillingPeriod p = lifecycle.carrySource(source, day);
        if (p != null) {
            return new Resolved(p, depth);
        }
        Edge in = edges.get(source.getId());
        if (in == null || depth >= MAX_CHAIN || in.source().getId().equals(source.getId())) {
            return null;
        }
        return resolve(in.source(), day, edges, depth + 1);
    }

    /** Barcha ko'chirish qirralari, yangi yozilma bo'yicha (bir nechta bo'lsa — eng kech ko'chirilgani). */
    private Map<Long, Edge> edges() {
        Map<Long, Edge> edges = new LinkedHashMap<>();
        Set<String> pairs = new HashSet<>();

        // LEDGER: TRANSFER_IN → TRANSFER_OUT
        List<BalanceTransaction> ins = transactionRepository.findByTypeOrderByIdAsc(BalanceTransactionType.TRANSFER_IN);
        Map<Long, BalanceTransaction> outs = transactionRepository.findAllById(ins.stream()
                .map(BalanceTransaction::getRelatedTxId).filter(Objects::nonNull).collect(Collectors.toSet()))
            .stream().collect(Collectors.toMap(BalanceTransaction::getId, Function.identity()));
        for (BalanceTransaction in : ins) {
            BalanceTransaction out = outs.get(in.getRelatedTxId());
            if (out == null || out.getType() != BalanceTransactionType.TRANSFER_OUT
                    || out.getStudentGroup() == null || in.getStudentGroup() == null) {
                continue;
            }
            StudentGroup src = out.getStudentGroup();
            StudentGroup tgt = in.getStudentGroup();
            if (src.getId().equals(tgt.getId()) || !isTransferredExit(src)) {
                continue;
            }
            LocalDate day = exitDate(src) != null ? exitDate(src) : out.getEffectiveDate();
            put(edges, new Edge(src, tgt, day, in, "LEDGER"));
            pairs.add(src.getId() + ">" + tgt.getId());
        }

        // LINK: qo'lda ko'chirish ta'miri (balans 0 bo'lsa ledger juftligi yo'q)
        for (EnrollmentTransferLink link : linkRepository.findAll()) {
            if (Source.FROZEN_READD.name().equals(link.getSource())
                    || pairs.contains(link.getOldStudentGroupId() + ">" + link.getNewStudentGroupId())) {
                continue;
            }
            StudentGroup src = studentGroupRepository.findById(link.getOldStudentGroupId()).orElse(null);
            StudentGroup tgt = studentGroupRepository.findById(link.getNewStudentGroupId()).orElse(null);
            if (src == null || tgt == null || !isTransferredExit(src) || exitDate(src) == null) {
                continue;
            }
            put(edges, new Edge(src, tgt, exitDate(src), null, "LINK"));
            pairs.add(src.getId() + ">" + tgt.getId());
        }

        // SIGNATURE: balans 0 — ledger izi yo'q transfer
        Set<Long> known = new HashSet<>(edges.keySet());
        for (StudentGroup src : studentGroupRepository.findByExitReasonCode(ExitReasonCode.TRANSFERRED)) {
            LocalDate day = exitDate(src);
            if (!isTransferredExit(src) || day == null || src.getStudent() == null) {
                continue;
            }
            // Faqat manbaning o'z davri (zanjirsiz) — SQL ko'rinishi bilan bir xil
            BillingPeriod direct = lifecycle.carrySource(src, day);
            if (direct == null) {
                continue;
            }
            LocalDate anchor = direct.getPeriodEnd().plusDays(1);
            for (StudentGroup tgt : studentGroupRepository.findByStudentId(src.getStudent().getId())) {
                if (tgt.getId() <= src.getId() || known.contains(tgt.getId()) || tgt.getJoinDate() == null
                        || Math.abs(ChronoUnit.DAYS.between(day, tgt.getJoinDate())) > SIGNATURE_WINDOW_DAYS
                        || !anchor.equals(tgt.getPaymentStartDate())
                        || pairs.contains(src.getId() + ">" + tgt.getId())) {
                    continue;
                }
                put(edges, new Edge(src, tgt, day, null, "SIGNATURE"));
            }
        }
        return edges;
    }

    private static void put(Map<Long, Edge> edges, Edge e) {
        Edge existing = edges.get(e.target().getId());
        if (existing == null || !existing.day().isAfter(e.day())) {
            edges.put(e.target().getId(), e);
        }
    }

    /** Eski yozilma guruhga ko'chirish bilan yopilgan (muzlatilmagan). */
    static boolean isTransferredExit(StudentGroup sg) {
        if (Boolean.TRUE.equals(sg.getIsActive()) || EnrollmentLifecycleService.isFrozen(sg)) {
            return false;
        }
        return sg.getExitReasonCode() == ExitReasonCode.TRANSFERRED
            || (sg.getExitReasonCode() == null && sg.getExitReason() != null
                && "TRANSFERRED".equals(sg.getExitReason().trim().toUpperCase(Locale.ROOT)));
    }

    private static LocalDate exitDate(StudentGroup sg) {
        return sg.getExitDate() != null ? sg.getExitDate() : sg.getLeaveDate();
    }

    // ── bajarish ────────────────────────────────────────────────────────

    private Row run(Candidate c, boolean dryRun) {
        if (c.skipReason() != null) {
            return template(true).execute(s -> row(c, studentGroupRepository.findById(c.studentGroupId()).orElseThrow(),
                "SKIPPED", c.skipReason(), null, BigDecimal.ZERO, null, null, null));
        }
        try {
            if (!dryRun) {
                return template(false).execute(s -> process(c));
            }
            Row[] holder = new Row[1];
            template(false).executeWithoutResult(s -> {
                try {
                    holder[0] = process(c);
                } finally {
                    s.setRollbackOnly();
                }
            });
            return holder[0];
        } catch (RuntimeException e) {
            log.error("Ko'chirilgan davr ta'miri yiqildi sg={}: {}", c.studentGroupId(), e.getMessage(), e);
            return template(true).execute(s -> row(c, studentGroupRepository.findById(c.studentGroupId()).orElseThrow(),
                "FAILED", "ERROR", e.getMessage(), BigDecimal.ZERO, null, null, null));
        }
    }

    private Row process(Candidate c) {
        StudentGroup sg = locks.lockEnrollmentWithStudent(c.studentId(), c.studentGroupId());
        BillingPeriod source = periodRepository.findById(c.sourcePeriodId()).orElseThrow();
        if (periodRepository.existsByStudentGroupIdAndPeriodStart(sg.getId(), source.getPeriodStart())) {
            return row(c, sg, "SKIPPED", "REPAIRED", null, BigDecimal.ZERO, null, null, null);
        }
        BigDecimal before = Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));
        BalanceTransaction in = c.transferInTxId() != null
            ? transactionRepository.findById(c.transferInTxId()).orElse(null) : null;
        BillingPeriod carried = lifecycle.carryCurrentPeriod(sg, source, in);
        if (carried == null) {
            return row(c, sg, "SKIPPED", "START_TAKEN", null, BigDecimal.ZERO, null, null, null);
        }

        String action = "CARRY";
        BigDecimal refund = BigDecimal.ZERO;
        if (EnrollmentLifecycleService.isFrozen(sg) && sg.getFrozenFrom() != null) {
            refund = EnrollmentLifecycleService.freezeRefund(carried.getPeriodStart(), carried.getPeriodEnd(),
                carried.getAmount(), carried.getRefundedAmount(), sg.getFrozenFrom());
            if (refund.signum() > 0) {
                ledger.post(LedgerService.Entry.builder()
                    .enrollment(sg)
                    .type(BalanceTransactionType.PERIOD_REFUND)
                    .amount(refund)
                    .effectiveDate(sg.getFrozenFrom())
                    .relatedTxId(lifecycle.refundRelatedTxId(carried))
                    .billingPeriodId(carried.getId())
                    .referenceId(source.getStudentGroupId())
                    .note(EnrollmentLifecycleService.NOTE_FREEZE_CARRIED_REPAIR + carried.getPeriodStart() + "–"
                        + carried.getPeriodEnd() + " (" + groupName(sg) + " dan muzlatilgan " + sg.getFrozenFrom()
                        + "; davr ko'chirishda o'tgan)")
                    .build());
                EnrollmentLifecycleService.addRefund(carried, refund);
                periodRepository.save(carried);
                action = "CARRY_FREEZE_REFUND";
            }
        } else if (!EnrollmentLifecycleService.isFrozen(sg)) {
            List<GroupEndDateDtos.Recalc> plan = recalcService.plan(sg).stream()
                .filter(r -> r.periodId().equals(carried.getId()))
                .toList();
            if (!plan.isEmpty()) {
                recalcService.apply(sg, plan);
                refund = plan.stream().map(GroupEndDateDtos.Recalc::diff).reduce(BigDecimal.ZERO, BigDecimal::add).negate();
                action = "CARRY_RECALC";
            }
        }
        snapshotService.refresh(sg);
        BigDecimal after = Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));
        log.info("Ko'chirilgan davr ta'miri sg={} ({}): manba davr {}, {} {}", sg.getId(), c.edgeKind(), source.getId(),
            action, refund);
        return row(c, sg, "APPLIED", null, null, refund, action, carried.getId(), new BigDecimal[]{before, after});
    }

    /** Aniq so'ralgan, lekin qirrasi topilmagan yozilma. */
    private Row notCandidate(Long id) {
        StudentGroup sg = studentGroupRepository.findById(id).orElse(null);
        if (sg == null) {
            return new Row(id, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, 0, null, BigDecimal.ZERO, null, null, "SKIPPED",
                "NOT_FOUND", reason("NOT_FOUND"), null);
        }
        Candidate c = new Candidate(id, sg.getStudent().getId(), null, null, null, null, 0, null, "NO_TRANSFER");
        return row(c, sg, "SKIPPED", "NO_TRANSFER", null, BigDecimal.ZERO, null, null, null);
    }

    private Row row(Candidate c, StudentGroup sg, String status, String code, String error, BigDecimal refund,
                    String action, Long carriedId, BigDecimal[] balances) {
        Student s = sg.getStudent();
        StudentGroup src = c.sourceStudentGroupId() != null
            ? studentGroupRepository.findById(c.sourceStudentGroupId()).orElse(null) : null;
        BillingPeriod p = c.sourcePeriodId() != null ? periodRepository.findById(c.sourcePeriodId()).orElse(null) : null;
        BalanceTransaction in = c.transferInTxId() != null
            ? transactionRepository.findById(c.transferInTxId()).orElse(null) : null;
        BigDecimal before = balances != null ? balances[0]
            : Money.nz(transactionRepository.sumAmountByStudentGroupId(sg.getId()));
        BigDecimal after = balances != null ? balances[1] : before;
        String state = EnrollmentLifecycleService.isFrozen(sg) ? "FROZEN"
            : Boolean.TRUE.equals(sg.getIsActive()) ? "ACTIVE" : "CLOSED";
        return new Row(sg.getId(), s != null ? s.getId() : null, s != null ? s.getAdmissionNumber() : null,
            s != null ? EnrollmentAudit.fullName(s) : null, sg.getGroup() != null ? sg.getGroup().getId() : null,
            groupName(sg), state, sg.getJoinDate(), sg.getPaymentStartDate(), sg.getFrozenFrom(), sg.getLeaveDate(),
            sg.getExitReasonCode() != null ? sg.getExitReasonCode().name() : null, c.edgeKind(),
            c.sourceStudentGroupId(), src != null ? groupName(src) : null, c.transferDate(),
            c.transferInTxId(), in != null ? Money.normalize(in.getAmount()) : null,
            in != null ? in.getEffectiveDate() : null, c.sourcePeriodId(), p != null ? p.getPeriodStart() : null,
            p != null ? p.getPeriodEnd() : null, p != null ? Money.normalize(Money.nz(p.getAmount())) : null,
            p != null ? Money.normalize(Money.nz(p.getRefundedAmount())) : null, c.depth(), action,
            Money.normalize(refund), Money.normalize(before), Money.normalize(after), status, code,
            error != null ? error : reason(code), carriedId);
    }

    static String reason(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "REPAIRED" -> "Ko'chirilgan davr allaqachon bor";
            case "NOT_AFFECTED" -> "Ko'chirish manbasida joriy davr yo'q yoki yozilma oylik emas / oraliq";
            case "OWN_PERIOD_OVERLAP" -> "Yozilmaning o'z davri manba davr bilan kesishadi — qo'lda ko'rib chiqing";
            case "BILLING_HOLD" -> "Yozilma billing hold'da (migratsiya kutilmoqda)";
            case "START_TAKEN" -> "Yozilmada shu boshli davr bor (UNIQUE) — qo'lda ko'rib chiqing";
            case "NO_TRANSFER" -> "Bu yozilmaga ko'chirish topilmadi";
            case "NOT_FOUND" -> "Yozilma topilmadi";
            default -> code;
        };
    }

    private static String groupName(StudentGroup sg) {
        return sg.getGroup() != null ? sg.getGroup().getGroupName() : null;
    }

    private TransactionTemplate template(boolean readOnly) {
        TransactionTemplate t = new TransactionTemplate(transactionManager);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        t.setReadOnly(readOnly);
        return t;
    }
}
