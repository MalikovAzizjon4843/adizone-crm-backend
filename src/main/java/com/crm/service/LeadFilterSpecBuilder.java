package com.crm.service;

import com.crm.dto.request.LeadFilter;
import com.crm.entity.Lead;
import com.crm.entity.Task;
import com.crm.entity.enums.StageCategory;
import com.crm.entity.enums.TaskStatus;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * {@link LeadFilter} → {@link Specification}. Ro'yxat, kanban hisoblagich/summalari va eksport AYNAN shu yerdan
 * o'tadi — filtr semantikasi bitta joyda.
 *
 * <p>Doira ({@link LeadScope}) har doim VA bilan qo'shiladi. Eski parametrlar avvalgidek: cheklangan
 * foydalanuvchida (SALES_MANAGER) {@code assignedUserId}/{@code operatorId} tashlanadi, {@code unassigned} faqat
 * doira biriktirilmaganlarni qamrasa qoladi. Yangi {@code assignees} esa doira bilan KESISHADI (begona xodim
 * tanlansa — bo'sh natija).
 *
 * <p>Vazifa filtri ({@code tasks}) faqat OCHIQ vazifalarga qaraydi va lidda shartga mos KAMIDA BITTA ochiq vazifa
 * bo'lsa mos keladi ({@code NONE} — ochiq vazifa umuman yo'q). Vaqt chegaralari {@code TaskService.getMy} bilan
 * bir xil: TODAY — hozirdan bugun oxirigacha (muddati o'tganlar KIRMAYDI), TOMORROW — ertangi kun, THIS_WEEK —
 * hozirdan joriy hafta (Du–Ya) oxirigacha, OVERDUE — muddati hozirdan oldin.
 */
@Component
@RequiredArgsConstructor
public class LeadFilterSpecBuilder {

    /** {@code assignees}/{@code rejectReasons}/{@code format} dagi maxsus qiymatlar. */
    public static final String UNASSIGNED = "unassigned";
    public static final String NONE = "none";

    /** Telefon solishtirishda tashlanadigan belgilar — {@code CallContactMatcher} formatlari bilan. */
    private static final List<String> PHONE_SEPARATORS = List.of(" ", "-", "(", ")", "+", ".");

    public enum TaskFilter { ANY, NONE, OVERDUE, TODAY, TOMORROW, THIS_WEEK }

    private final LeadStageService leadStageService;

    public Specification<Lead> build(LeadFilter filter, LeadScope scope) {
        LeadFilter f = filter != null ? filter : new LeadFilter();
        List<Specification<Lead>> parts = new ArrayList<>();

        legacy(f, scope, parts);

        stageRestriction(f).ifPresent(codes -> parts.add(statusIn(codes)));

        List<String> sources = upper(f.getSources());
        if (!sources.isEmpty()) {
            parts.add((root, query, cb) -> cb.upper(root.get("source")).in(sources));
        }

        assignees(f.getAssignees(), parts);

        List<Long> creators = longs("createdBy", f.getCreatedBy());
        if (!creators.isEmpty()) {
            parts.add((root, query, cb) -> root.get("createdBy").get("id").in(creators));
        }

        createdRange(f.getCreatedFrom(), "createdFrom", f.getCreatedTo(), "createdTo", parts);

        if (!isBlank(f.getTasks())) {
            parts.add(tasks(parseTaskFilter(f.getTasks())));
        }

        BigDecimal min = decimal("amountMin", f.getAmountMin());
        BigDecimal max = decimal("amountMax", f.getAmountMax());
        if (min != null) {
            parts.add((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("amount"), min));
        }
        if (max != null) {
            parts.add((root, query, cb) -> cb.lessThanOrEqualTo(root.get("amount"), max));
        }

        if (!isBlank(f.getPhone())) {
            parts.add(phone(f.getPhone().trim()));
        }
        if (!isBlank(f.getName())) {
            String term = "%" + likeEscape(f.getName().trim().toLowerCase(Locale.ROOT)) + "%";
            parts.add((root, query, cb) -> cb.like(cb.lower(root.get("fullName")), term, '\\'));
        }

        formats(f.getFormat(), parts);
        rejectReasons(f.getRejectReasons(), parts);
        metaIds(f.getAds(), "metaAdId", parts);
        metaIds(f.getCampaigns(), "metaCampaignId", parts);
        metaIds(f.getUtmSource(), "utmSource", parts);
        metaIds(f.getUtmCampaign(), "utmCampaign", parts);
        metaIds(f.getUtmContent(), "utmContent", parts);

        pipelineOf(f).ifPresent(pid -> parts.add(pipelineSpec(pid)));

        Specification<Lead> spec = Specification.where(null);
        for (Specification<Lead> part : parts) {
            spec = spec.and(part);
        }
        return spec.and(scope.toSpec());
    }

    /** {@code pipelineId=all} — voronka cheklovisiz. */
    public static final String ALL_PIPELINES = "all";

    /**
     * Filtr voronkasi (V101): berilmagan — default voronka; {@code all} — cheklovsiz (bo'sh); id yoki kod — shu
     * voronka (noma'lum — 400 {@code leadPipeline.notFound}). Default voronka hali yo'q bo'lsa — cheklovsiz.
     */
    public Optional<Long> pipelineOf(LeadFilter f) {
        String raw = f != null ? f.getPipelineId() : null;
        if (isBlank(raw)) {
            return Optional.ofNullable(leadStageService.defaultPipelineId());
        }
        if (ALL_PIPELINES.equalsIgnoreCase(raw.trim())) {
            return Optional.empty();
        }
        return Optional.of(leadStageService.requirePipeline(raw).id());
    }

    /** Lid shu voronkadami ({@code pipelineId} berilgan bo'lsa — aniq berilgan, default emas). */
    public boolean pipelineExplicit(LeadFilter f) {
        return f != null && !isBlank(f.getPipelineId()) && !ALL_PIPELINES.equalsIgnoreCase(f.getPipelineId().trim());
    }

    /**
     * Voronka sharti. Default voronka — {@code status NOT IN (boshqa voronkalar kodlari)}: bosqichi o'chirilgan eski
     * lidlar ham shu yerda qoladi (avvalgi yagona voronka). Boshqasi — {@code status IN (shu voronka kodlari)}.
     */
    public Specification<Lead> pipelineSpec(Long pipelineId) {
        if (Objects.equals(pipelineId, leadStageService.defaultPipelineId())) {
            List<String> others = List.copyOf(leadStageService.codesOutsidePipeline(pipelineId));
            return (root, query, cb) -> others.isEmpty() ? cb.conjunction() : cb.not(root.get("status").in(others));
        }
        return statusIn(leadStageService.codesOfPipeline(pipelineId));
    }

    /**
     * Bosqich cheklovi: {@code stages}, {@code stageId}, {@code categories} (berilganlarining KESISHMASI).
     * Hech biri berilmasa — bo'sh. Kanban shu to'plamdagi ustunlarnigina qaytaradi.
     */
    public Optional<Set<String>> stageRestriction(LeadFilter f) {
        Set<String> result = null;
        List<String> stageCodes = upper(f.getStages());
        if (!stageCodes.isEmpty()) {
            result = new LinkedHashSet<>(stageCodes);
        }
        List<Long> stageIds = longs("stageId", f.getStageId());
        if (!stageIds.isEmpty()) {
            result = intersect(result, leadStageService.codesByIds(stageIds));
        }
        List<String> rawCategories = split(f.getCategories());
        if (!rawCategories.isEmpty()) {
            List<StageCategory> categories = new ArrayList<>();
            for (String raw : rawCategories) {
                StageCategory c = StageCategory.parseOrNull(raw);
                if (c == null) {
                    throw invalid("categories", raw);
                }
                categories.add(c);
            }
            result = intersect(result, leadStageService.codesOfCategories(categories));
        }
        return Optional.ofNullable(result);
    }

    // ── Eski parametrlar (LeadService.buildLeadSpec bilan bir xil) ──────

    private void legacy(LeadFilter f, LeadScope scope, List<Specification<Lead>> parts) {
        if (!isBlank(f.getSource())) {
            List<String> sources = upper(List.of(f.getSource()));
            if (!sources.isEmpty()) {
                parts.add((root, query, cb) -> cb.upper(root.get("source")).in(sources));
            }
        }
        if (!isBlank(f.getStatus())) {
            // Filtr uchun ATAYLAB requireActiveCode ishlatilmaydi: o'chirilgan bosqichdagi eski lidlarni ham izlash kerak
            List<String> statuses = upper(List.of(f.getStatus()));
            parts.add(statusIn(statuses));
        }
        Long assignee = f.getAssignedUserId() != null ? f.getAssignedUserId() : f.getOperatorId();
        if (assignee != null && scope.isAll()) {
            parts.add((root, query, cb) -> cb.equal(root.get("assignedUser").get("id"), assignee));
        }
        if (Boolean.TRUE.equals(f.getUnassigned()) && scope.includeUnassigned()) {
            parts.add((root, query, cb) -> cb.isNull(root.get("assignedUser")));
        }
        if (!isBlank(f.getSearch())) {
            String term = "%" + f.getSearch().trim().toLowerCase(Locale.ROOT) + "%";
            String phoneTerm = "%" + f.getSearch().trim() + "%";
            parts.add((root, query, cb) -> cb.or(
                cb.like(cb.lower(root.get("fullName")), term),
                cb.like(root.get("phone"), phoneTerm)));
        }
        createdRange(f.getFromDate(), "fromDate", f.getToDate(), "toDate", parts);
    }

    // ── Yangi parametrlar ───────────────────────────────────────────────

    private void assignees(List<String> raw, List<Specification<Lead>> parts) {
        List<String> values = split(raw);
        if (values.isEmpty()) {
            return;
        }
        boolean unassigned = false;
        List<Long> ids = new ArrayList<>();
        for (String v : values) {
            if (UNASSIGNED.equalsIgnoreCase(v) || NONE.equalsIgnoreCase(v)) {
                unassigned = true;
            } else {
                ids.add(parseLong("assignees", v));
            }
        }
        boolean withNull = unassigned;
        parts.add((root, query, cb) -> {
            List<Predicate> or = new ArrayList<>();
            if (!ids.isEmpty()) {
                or.add(root.get("assignedUser").get("id").in(ids));
            }
            if (withNull) {
                or.add(cb.isNull(root.get("assignedUser")));
            }
            return cb.or(or.toArray(Predicate[]::new));
        });
    }

    private void formats(List<String> raw, List<Specification<Lead>> parts) {
        List<String> values = split(raw);
        if (values.isEmpty()) {
            return;
        }
        boolean none = values.stream().anyMatch(NONE::equalsIgnoreCase);
        List<String> codes = values.stream().filter(v -> !NONE.equalsIgnoreCase(v))
            .map(v -> v.toUpperCase(Locale.ROOT)).distinct().toList();
        parts.add((root, query, cb) -> {
            List<Predicate> or = new ArrayList<>();
            if (!codes.isEmpty()) {
                or.add(cb.upper(root.get("format")).in(codes));
            }
            if (none) {
                or.add(cb.isNull(root.get("format")));
            }
            return cb.or(or.toArray(Predicate[]::new));
        });
    }

    /** Meta reklama / kampaniya ID lari, UTM qiymatlari (aynan) va/yoki {@code none} — qiymati yo'q lidlar (V98, V101). */
    private void metaIds(List<String> raw, String attribute, List<Specification<Lead>> parts) {
        List<String> values = split(raw);
        if (values.isEmpty()) {
            return;
        }
        boolean none = values.stream().anyMatch(NONE::equalsIgnoreCase);
        List<String> ids = values.stream().filter(v -> !NONE.equalsIgnoreCase(v)).map(String::trim).distinct().toList();
        parts.add((root, query, cb) -> {
            List<Predicate> or = new ArrayList<>();
            if (!ids.isEmpty()) {
                or.add(root.get(attribute).in(ids));
            }
            if (none) {
                or.add(cb.isNull(root.get(attribute)));
            }
            return cb.or(or.toArray(Predicate[]::new));
        });
    }

    /** Faqat rad etish bosqichidagi lidlar; id lar — shu sabab, {@code none} — sababsiz (eski / ilovadan). */
    private void rejectReasons(List<String> raw, List<Specification<Lead>> parts) {
        List<String> values = split(raw);
        if (values.isEmpty()) {
            return;
        }
        boolean none = false;
        List<Long> ids = new ArrayList<>();
        for (String v : values) {
            if (NONE.equalsIgnoreCase(v)) {
                none = true;
            } else {
                ids.add(parseLong("rejectReasons", v));
            }
        }
        Set<String> rejected = leadStageService.rejectedCodes();
        boolean withNull = none;
        parts.add((root, query, cb) -> {
            if (rejected.isEmpty()) {
                return cb.disjunction();
            }
            List<Predicate> or = new ArrayList<>();
            if (!ids.isEmpty()) {
                or.add(root.get("rejectReason").get("id").in(ids));
            }
            if (withNull) {
                or.add(cb.isNull(root.get("rejectReason")));
            }
            return cb.and(root.get("status").in(rejected), cb.or(or.toArray(Predicate[]::new)));
        });
    }

    private Specification<Lead> tasks(TaskFilter filter) {
        // TaskService bilan bir xil soat (tizim vaqti) — "muddati o'tgan" ikki joyda bir xil bo'lsin
        LocalDateTime current = LocalDateTime.now();
        LocalDate today = current.toLocalDate();
        LocalDateTime tomorrow = today.plusDays(1).atStartOfDay();
        LocalDateTime dayAfter = today.plusDays(2).atStartOfDay();
        LocalDateTime nextMonday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay();
        return (root, query, cb) -> {
            Subquery<Long> sub = query.subquery(Long.class);
            Root<Task> t = sub.from(Task.class);
            List<Predicate> where = new ArrayList<>();
            where.add(cb.equal(t.get("lead"), root));
            where.add(cb.equal(t.get("status"), TaskStatus.OPEN));
            Expression<LocalDateTime> due = t.get("dueAt");
            switch (filter) {
                case OVERDUE -> where.add(cb.lessThan(due, current));
                case TODAY -> {
                    where.add(cb.greaterThanOrEqualTo(due, current));
                    where.add(cb.lessThan(due, tomorrow));
                }
                case TOMORROW -> {
                    where.add(cb.greaterThanOrEqualTo(due, tomorrow));
                    where.add(cb.lessThan(due, dayAfter));
                }
                case THIS_WEEK -> {
                    where.add(cb.greaterThanOrEqualTo(due, current));
                    where.add(cb.lessThan(due, nextMonday));
                }
                case ANY, NONE -> { }
            }
            sub.select(t.get("id")).where(where.toArray(Predicate[]::new));
            Predicate exists = cb.exists(sub);
            return filter == TaskFilter.NONE ? cb.not(exists) : exists;
        };
    }

    /** Faqat raqamlar: "90 123-45" → lid telefonidagi ajratgichlar olib tashlangan qatorda {@code %9012345%}. */
    private static Specification<Lead> phone(String raw) {
        String digits = raw.replaceAll("\\D", "");
        if (digits.isEmpty()) {
            String term = "%" + likeEscape(raw) + "%";
            return (root, query, cb) -> cb.or(
                cb.like(root.get("phone"), term, '\\'),
                cb.like(root.get("parentPhone"), term, '\\'));
        }
        String term = "%" + digits + "%";
        return (root, query, cb) -> cb.or(
            cb.like(digitsOnly(cb, root.get("phone")), term),
            cb.like(digitsOnly(cb, root.get("parentPhone")), term));
    }

    /** {@code replace(replace(...))} — {@code regexp_replace} H2 va PostgreSQL da bayroqlari bilan farq qiladi. */
    private static Expression<String> digitsOnly(CriteriaBuilder cb, Expression<String> column) {
        Expression<String> e = column;
        for (String sep : PHONE_SEPARATORS) {
            e = cb.function("replace", String.class, e, cb.literal(sep), cb.literal(""));
        }
        return e;
    }

    private void createdRange(String fromRaw, String fromName, String toRaw, String toName,
                              List<Specification<Lead>> parts) {
        if (!isBlank(fromRaw)) {
            LocalDateTime start = parseDate(fromRaw, fromName).atStartOfDay();
            parts.add((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), start));
        }
        if (!isBlank(toRaw)) {
            LocalDateTime exclusiveEnd = parseDate(toRaw, toName).plusDays(1).atStartOfDay();
            parts.add((root, query, cb) -> cb.lessThan(root.get("createdAt"), exclusiveEnd));
        }
    }

    private static Specification<Lead> statusIn(Collection<String> codes) {
        List<String> list = List.copyOf(codes);
        return (root, query, cb) -> list.isEmpty() ? cb.disjunction() : root.get("status").in(list);
    }

    // ── Parsing ─────────────────────────────────────────────────────────

    public static TaskFilter parseTaskFilter(String raw) {
        try {
            return TaskFilter.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("tasks", raw);
        }
    }

    private static LocalDate parseDate(String raw, String param) {
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            // Eski xabar (fromDate/toDate) — o'zgarishsiz
            throw new BadRequestException("Noto'g'ri " + param + " formati (yyyy-MM-dd): " + raw);
        }
    }

    private static BigDecimal decimal(String param, String raw) {
        if (isBlank(raw)) {
            return null;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw invalid(param, raw);
        }
    }

    private static List<Long> longs(String param, List<String> raw) {
        return split(raw).stream().map(v -> parseLong(param, v)).distinct().toList();
    }

    private static Long parseLong(String param, String raw) {
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw invalid(param, raw);
        }
    }

    /** Takrorlanuvchi va vergulli qiymatlar → tekis ro'yxat (bo'shlar tashlanadi). */
    static List<String> split(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String item : raw) {
            if (item == null) {
                continue;
            }
            for (String part : item.split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    private static List<String> upper(List<String> raw) {
        return split(raw).stream().map(v -> v.toUpperCase(Locale.ROOT)).distinct().toList();
    }

    private static Set<String> intersect(Set<String> current, Collection<String> next) {
        Set<String> n = new LinkedHashSet<>(next);
        if (current == null) {
            return n;
        }
        current.retainAll(n);
        return current;
    }

    private static String likeEscape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static CodedException invalid(String param, String value) {
        return CodedException.badRequest("lead.filter.invalid", param, Objects.toString(value, ""));
    }
}
