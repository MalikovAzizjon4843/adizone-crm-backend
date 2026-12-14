package com.crm.dashboard;

import com.crm.config.Messages;
import com.crm.dashboard.AnalyticsDtos.SourceGroupBy;
import com.crm.dashboard.AnalyticsDtos.SourceReport;
import com.crm.dashboard.AnalyticsDtos.SourceRow;
import com.crm.dashboard.AnalyticsDtos.StudentSourceRow;
import com.crm.dashboard.AnalyticsDtos.StudentsBySource;
import com.crm.dto.response.MetaAdDtos;
import com.crm.dto.response.UtmDtos;
import com.crm.entity.Lead;
import com.crm.entity.MetaAd;
import com.crm.entity.MetaLeadForm;
import com.crm.entity.Student;
import com.crm.entity.enums.PaymentStatus;
import com.crm.exception.CodedException;
import com.crm.entity.enums.UserRole;
import com.crm.service.LeadStageService;
import com.crm.service.TargetologPolicy;
import com.crm.util.SourceCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Manba statistikasi — o'quvchilar qayerdan kelgan.
 *
 * <p><b>{@code GET /api/analytics/sources}</b> — kogorta: {@code [from, to]} kunlarida
 * (Asia/Tashkent, {@code [from 00:00, to+1 00:00)}) yaratilgan lidlar; har birining HOZIRGACHA
 * yetgan qadamlari. Tashrif — {@code leads.visited_at} (VISITED voronka qadami yoki birinchi davomat),
 * konvertatsiya — lid o'quvchiga aylangan, birinchi to'lov / tushum — shu o'quvchining PAID,
 * {@code cash_amount > 0} to'lovlari (bugungacha). Importlar default chiqariladi — analitika
 * overview bilan bir xil to'plam ({@link FunnelMetricsService#cohortLeadFacts}).
 *
 * <p><b>{@code GET /api/analytics/students-by-source}</b> — hozir o'qiyotganlar: kamida bitta
 * {@code is_active = true AND leave_date IS NULL} yozilmasi bor o'quvchilar, {@code students.source} bo'yicha.
 *
 * <p>Manbasiz qiymatlar doim alohida {@link SourceCatalog#UNKNOWN} qatorida, ro'yxat oxirida.
 */
@Service
@RequiredArgsConstructor
public class SourceAnalyticsService {

    private final DashboardQueries queries;
    private final Messages messages;
    private final Clock billingClock;
    private final LeadStageService leadStageService;
    /** V103: TARGETOLOG — tushum ({@code app.roles.targetolog.show-revenue}) va voronka ko'rinishi. */
    private final TargetologPolicy targetologPolicy;

    /** Ixtiyoriy {@code pipelineId} (id yoki kod): bo'sh — sotuv voronkalari ({@code counts_in_sales}); aks holda shu voronka. */
    private Long pipelineOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        LeadStageService.PipelineView p = leadStageService.requirePipeline(raw.trim());
        // V103: TARGETOLOG — faqat sotuv voronkalari; boshqasi (HR) — 404, lid kartasi kabi borligi ham bilinmasin
        if (targetologPolicy.isCurrent() && !p.visibleTo(UserRole.TARGETOLOG)) {
            throw CodedException.notFound("leadPipeline.notFound", raw);
        }
        return p.id();
    }

    // ── V103: TARGETOLOG uchun tushum (revenue) — show-revenue=false bo'lsa null ──

    private SourceRow shown(SourceRow r) {
        return !targetologPolicy.hideRevenue() ? r : new SourceRow(r.key(), r.label(), r.leads(), r.visited(),
            r.converted(), r.firstPayments(), null, r.conversionPercent());
    }

    private MetaAdDtos.AdRow shown(MetaAdDtos.AdRow r) {
        return !targetologPolicy.hideRevenue() ? r : new MetaAdDtos.AdRow(r.key(), r.adName(), r.adsetName(),
            r.campaignId(), r.campaignName(), r.thumbnailUrl(), r.leads(), r.converted(), r.paid(), null,
            r.conversionPercent(), r.paidPercent());
    }

    private UtmDtos.UtmRow shown(UtmDtos.UtmRow r) {
        return !targetologPolicy.hideRevenue() ? r : new UtmDtos.UtmRow(r.key(), r.source(), r.campaign(), r.leads(),
            r.converted(), r.paid(), null, r.conversionPercent(), r.paidPercent());
    }

    @Transactional(readOnly = true)
    public SourceReport sources(LocalDate from, LocalDate to, String groupBy, Boolean includeImported) {
        return sources(from, to, groupBy, includeImported, null);
    }

    /** {@link #sources(LocalDate, LocalDate, String, Boolean)} + ixtiyoriy voronka (V101; standart — sotuv voronkalari). */
    @Transactional(readOnly = true)
    public SourceReport sources(LocalDate from, LocalDate to, String groupBy, Boolean includeImported,
                                String pipelineId) {
        LocalDate today = LocalDate.now(billingClock);
        LocalDate f = from != null ? from : (to != null ? to : today).withDayOfMonth(1);
        LocalDate t = to != null ? to : (f.isAfter(today) ? f : today);
        if (t.isBefore(f) || ChronoUnit.DAYS.between(f, t) + 1 > DashboardPeriod.MAX_CUSTOM_DAYS) {
            throw CodedException.badRequest("analytics.period.invalid", DashboardPeriod.MAX_CUSTOM_DAYS);
        }
        SourceGroupBy g = parseGroupBy(groupBy);
        boolean withImported = Boolean.TRUE.equals(includeImported);
        Long pipeline = pipelineOf(pipelineId);

        List<Lead> cohort = queries.leadsCreated(f.atStartOfDay(), t.plusDays(1).atStartOfDay(), pipeline).stream()
            .filter(l -> withImported || l.getImportBatch() == null)
            .toList();
        Map<Long, Student> students = queries.studentsByLead(cohort.stream().map(Lead::getId).toList());
        java.util.Set<Long> payers = new java.util.HashSet<>();
        Map<Long, BigDecimal> revenueByStudent = new HashMap<>();
        loadPayments(students.values().stream().map(Student::getId).toList(), today, payers, revenueByStudent);

        Function<Lead, String> keyOf = g == SourceGroupBy.SOURCE
            ? l -> SourceCatalog.keyOf(l.getSource())
            : l -> l.getMetaFormId() != null && !l.getMetaFormId().isBlank()
                ? l.getMetaFormId().trim() : SourceCatalog.UNKNOWN;

        Map<String, Acc> byKey = new LinkedHashMap<>();
        Acc total = new Acc();
        for (Lead l : cohort) {
            Student s = students.get(l.getId());
            Acc acc = byKey.computeIfAbsent(keyOf.apply(l), k -> new Acc());
            boolean visited = l.getVisitedAt() != null;
            boolean converted = s != null || l.getConvertedAt() != null;
            boolean paid = s != null && payers.contains(s.getId());
            BigDecimal revenue = s != null ? revenueByStudent.getOrDefault(s.getId(), BigDecimal.ZERO) : BigDecimal.ZERO;
            acc.add(visited, converted, paid, revenue);
            total.add(visited, converted, paid, revenue);
        }
        byKey.putIfAbsent(SourceCatalog.UNKNOWN, new Acc());

        Map<String, String> formNames = g == SourceGroupBy.META_FORM ? metaFormNames(byKey.keySet()) : Map.of();
        List<SourceRow> rows = new ArrayList<>();
        byKey.forEach((key, acc) -> rows.add(acc.row(key, label(g, key, formNames))));
        rows.sort(unknownLast(SourceRow::key, Comparator.comparingLong(SourceRow::leads).reversed()
            .thenComparing(SourceRow::key)));
        return new SourceReport(f, t, g, withImported, shown(total.row("TOTAL", null)),
            rows.stream().map(this::shown).toList());
    }

    /**
     * Meta reklamalari bo'yicha (V98): davrda yaratilgan Meta lidlari ({@code meta_leadgen_id} bor) {@code ad_id}
     * bo'yicha — lidlar, o'quvchiga aylanganlar, to'laganlar (kamida bitta PAID, cash &gt; 0), tushum, konversiya %.
     * Reklamasiz (organik / ID si yo'q) — {@code NONE} qatori, oxirida. Nomlar — lid ustunlari, bo'lmasa {@code meta_ads}
     * keshi. Davr qoidasi {@link #sources} bilan bir xil.
     */
    @Transactional(readOnly = true)
    public MetaAdDtos.AdReport leadsByAd(LocalDate from, LocalDate to) {
        return leadsByAd(from, to, null);
    }

    /** {@link #leadsByAd(LocalDate, LocalDate)} + ixtiyoriy voronka (V101; standart — sotuv voronkalari). */
    @Transactional(readOnly = true)
    public MetaAdDtos.AdReport leadsByAd(LocalDate from, LocalDate to, String pipelineId) {
        LocalDate today = LocalDate.now(billingClock);
        LocalDate f = from != null ? from : (to != null ? to : today).withDayOfMonth(1);
        LocalDate t = to != null ? to : (f.isAfter(today) ? f : today);
        if (t.isBefore(f) || ChronoUnit.DAYS.between(f, t) + 1 > DashboardPeriod.MAX_CUSTOM_DAYS) {
            throw CodedException.badRequest("analytics.period.invalid", DashboardPeriod.MAX_CUSTOM_DAYS);
        }
        Long pipeline = pipelineOf(pipelineId);
        List<Lead> cohort = queries.leadsCreated(f.atStartOfDay(), t.plusDays(1).atStartOfDay(), pipeline).stream()
            .filter(l -> l.getMetaLeadgenId() != null && !l.getMetaLeadgenId().isBlank())
            .toList();
        Map<Long, Student> students = queries.studentsByLead(cohort.stream().map(Lead::getId).toList());
        java.util.Set<Long> payers = new java.util.HashSet<>();
        Map<Long, BigDecimal> revenueByStudent = new HashMap<>();
        loadPayments(students.values().stream().map(Student::getId).toList(), today, payers, revenueByStudent);

        Map<String, Acc> byAd = new LinkedHashMap<>();
        Map<String, Lead> sample = new HashMap<>();
        Acc total = new Acc();
        for (Lead l : cohort) {
            String key = l.getMetaAdId() != null && !l.getMetaAdId().isBlank() ? l.getMetaAdId().trim() : "NONE";
            Student s = students.get(l.getId());
            boolean converted = s != null || l.getConvertedAt() != null;
            boolean paid = s != null && payers.contains(s.getId());
            BigDecimal revenue = s != null ? revenueByStudent.getOrDefault(s.getId(), BigDecimal.ZERO) : BigDecimal.ZERO;
            byAd.computeIfAbsent(key, k -> new Acc()).add(l.getVisitedAt() != null, converted, paid, revenue);
            total.add(l.getVisitedAt() != null, converted, paid, revenue);
            Lead prev = sample.get(key);
            if (prev == null || (prev.getMetaAdName() == null && l.getMetaAdName() != null)) {
                sample.put(key, l);
            }
        }
        Map<String, MetaAd> ads = new HashMap<>();
        List<String> adIds = byAd.keySet().stream().filter(k -> !"NONE".equals(k)).toList();
        if (!adIds.isEmpty()) {
            queries.em().createQuery("SELECT a FROM MetaAd a WHERE a.adId IN :ids", MetaAd.class)
                .setParameter("ids", adIds).getResultList().forEach(a -> ads.put(a.getAdId(), a));
        }
        List<MetaAdDtos.AdRow> rows = new ArrayList<>();
        byAd.forEach((key, acc) -> {
            Lead l = sample.get(key);
            MetaAd ad = ads.get(key);
            rows.add(adRow(key, acc,
                firstNonBlank(l != null ? l.getMetaAdName() : null, ad != null ? ad.getAdName() : null),
                firstNonBlank(l != null ? l.getMetaAdsetName() : null, ad != null ? ad.getAdsetName() : null),
                firstNonBlank(l != null ? l.getMetaCampaignId() : null, ad != null ? ad.getCampaignId() : null),
                firstNonBlank(l != null ? l.getMetaCampaignName() : null, ad != null ? ad.getCampaignName() : null),
                ad != null ? ad.getThumbnailUrl() : null));
        });
        rows.sort(Comparator.comparing((MetaAdDtos.AdRow r) -> "NONE".equals(r.key()))
            .thenComparing(Comparator.comparingLong(MetaAdDtos.AdRow::leads).reversed())
            .thenComparing(MetaAdDtos.AdRow::key));
        return new MetaAdDtos.AdReport(f, t,
            shown(adRow("TOTAL", total, null, null, null, null, null)), rows.stream().map(this::shown).toList());
    }

    /** leads-by-utm guruhlash. */
    public enum UtmGroupBy { CAMPAIGN, CONTENT, SOURCE }

    /** UTM siz qator kaliti. */
    public static final String UTM_NONE = "NONE";

    /**
     * Sayt UTM atributsiyasi (V101) — {@code GET /api/analytics/leads-by-utm}. Kogorta: davrda yaratilgan lidlar
     * (davr qoidasi {@link #sources} bilan bir xil, importlar chiqariladi), Meta lid-formalaridan kelmagan
     * ({@code meta_leadgen_id} yo'q) va (a) UTM si bor YOKI (b) manbasi {@code WEBSITE}. Guruhlash:
     * {@code campaign} (standart) — {@code utm_campaign}; {@code content} — {@code utm_content} (kreativ);
     * {@code source} — {@code utm_source}. Qiymat katta-kichik harfga sezgir emas (kalit — kichik harf, ko'rinish —
     * birinchi uchragani). UTM siz sayt lidlari — {@code NONE} qatori, oxirida. Ko'rsatkichlar leads-by-ad bilan bir xil:
     * lidlar, o'quvchiga aylangan, to'lagan (PAID, cash &gt; 0), tushum, konversiya %. Standart — faqat
     * {@code counts_in_sales} voronkalar; {@code pipelineId} — aniq voronka.
     */
    @Transactional(readOnly = true)
    public UtmDtos.UtmReport leadsByUtm(LocalDate from, LocalDate to, String groupBy, String pipelineId) {
        LocalDate today = LocalDate.now(billingClock);
        LocalDate f = from != null ? from : (to != null ? to : today).withDayOfMonth(1);
        LocalDate t = to != null ? to : (f.isAfter(today) ? f : today);
        if (t.isBefore(f) || ChronoUnit.DAYS.between(f, t) + 1 > DashboardPeriod.MAX_CUSTOM_DAYS) {
            throw CodedException.badRequest("analytics.period.invalid", DashboardPeriod.MAX_CUSTOM_DAYS);
        }
        UtmGroupBy g = parseUtmGroupBy(groupBy);
        Long pipeline = pipelineOf(pipelineId);
        List<Lead> cohort = queries.leadsCreated(f.atStartOfDay(), t.plusDays(1).atStartOfDay(), pipeline).stream()
            .filter(l -> l.getImportBatch() == null)
            .filter(l -> l.getMetaLeadgenId() == null || l.getMetaLeadgenId().isBlank())
            .filter(l -> hasUtm(l) || "WEBSITE".equalsIgnoreCase(trimToNull(l.getSource())))
            .toList();
        Map<Long, Student> students = queries.studentsByLead(cohort.stream().map(Lead::getId).toList());
        java.util.Set<Long> payers = new java.util.HashSet<>();
        Map<Long, BigDecimal> revenueByStudent = new HashMap<>();
        loadPayments(students.values().stream().map(Student::getId).toList(), today, payers, revenueByStudent);

        Map<String, Acc> byKey = new LinkedHashMap<>();
        Map<String, String[]> display = new HashMap<>();
        Acc total = new Acc();
        for (Lead l : cohort) {
            String value = trimToNull(switch (g) {
                case CAMPAIGN -> l.getUtmCampaign();
                case CONTENT -> l.getUtmContent();
                case SOURCE -> l.getUtmSource();
            });
            String key = value != null ? value.toLowerCase(Locale.ROOT) : UTM_NONE;
            Student s = students.get(l.getId());
            boolean converted = s != null || l.getConvertedAt() != null;
            boolean paid = s != null && payers.contains(s.getId());
            BigDecimal revenue = s != null ? revenueByStudent.getOrDefault(s.getId(), BigDecimal.ZERO) : BigDecimal.ZERO;
            byKey.computeIfAbsent(key, k -> new Acc()).add(l.getVisitedAt() != null, converted, paid, revenue);
            total.add(l.getVisitedAt() != null, converted, paid, revenue);
            String[] shown = display.computeIfAbsent(key, k -> new String[] {value, null, null});
            if (shown[1] == null) {
                shown[1] = trimToNull(l.getUtmSource());
            }
            if (shown[2] == null) {
                shown[2] = trimToNull(l.getUtmCampaign());
            }
        }
        List<UtmDtos.UtmRow> rows = new ArrayList<>();
        byKey.forEach((key, acc) -> {
            String[] shown = display.get(key);
            rows.add(utmRow(UTM_NONE.equals(key) ? UTM_NONE : shown[0], shown[1], shown[2], acc));
        });
        rows.sort(Comparator.comparing((UtmDtos.UtmRow r) -> UTM_NONE.equals(r.key()))
            .thenComparing(Comparator.comparingLong(UtmDtos.UtmRow::leads).reversed())
            .thenComparing(UtmDtos.UtmRow::key, String.CASE_INSENSITIVE_ORDER));
        return new UtmDtos.UtmReport(f, t, g.name().toLowerCase(Locale.ROOT), pipeline,
            shown(utmRow("TOTAL", null, null, total)), rows.stream().map(this::shown).toList());
    }

    private static UtmDtos.UtmRow utmRow(String key, String source, String campaign, Acc acc) {
        return new UtmDtos.UtmRow(key, source, campaign, acc.leads, acc.converted, acc.firstPayments, acc.revenue,
            Ratios.percent(acc.converted, acc.leads), Ratios.percent(acc.firstPayments, acc.leads));
    }

    private static boolean hasUtm(Lead l) {
        return trimToNull(l.getUtmSource()) != null || trimToNull(l.getUtmMedium()) != null
            || trimToNull(l.getUtmCampaign()) != null || trimToNull(l.getUtmContent()) != null
            || trimToNull(l.getUtmTerm()) != null;
    }

    private static String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static UtmGroupBy parseUtmGroupBy(String raw) {
        if (raw == null || raw.isBlank()) {
            return UtmGroupBy.CAMPAIGN;
        }
        try {
            return UtmGroupBy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw CodedException.badRequest("analytics.utm.groupBy.invalid", raw);
        }
    }

    private static MetaAdDtos.AdRow adRow(String key, Acc acc, String adName, String adsetName,
                                                              String campaignId, String campaignName, String thumbnail) {
        return new MetaAdDtos.AdRow(key, adName, adsetName, campaignId, campaignName, thumbnail,
            acc.leads, acc.converted, acc.firstPayments, acc.revenue, Ratios.percent(acc.converted, acc.leads),
            Ratios.percent(acc.firstPayments, acc.leads));
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b != null && !b.isBlank() ? b : null);
    }

    @Transactional(readOnly = true)
    public StudentsBySource studentsBySource() {
        List<Object[]> active = queries.em().createQuery("""
                SELECT DISTINCT s.id, s.source FROM StudentGroup sg JOIN sg.student s
                WHERE sg.isActive = true AND sg.leaveDate IS NULL
                """, Object[].class).getResultList();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Object[] row : active) {
            counts.merge(SourceCatalog.keyOf((String) row[1]), 1L, Long::sum);
        }
        counts.putIfAbsent(SourceCatalog.UNKNOWN, 0L);
        long total = active.size();
        List<StudentSourceRow> rows = new ArrayList<>();
        counts.forEach((key, n) -> rows.add(new StudentSourceRow(key, label(SourceGroupBy.SOURCE, key, Map.of()),
            n, Ratios.percent(n, total))));
        rows.sort(unknownLast(StudentSourceRow::source, Comparator.comparingLong(StudentSourceRow::students).reversed()
            .thenComparing(StudentSourceRow::source)));
        return new StudentsBySource(LocalDate.now(billingClock), total, rows);
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    /** Kamida bitta PAID, {@code cash_amount &gt; 0} to'lovi bor o'quvchilar va ularning Σ cash_amount (bugungacha). */
    private void loadPayments(List<Long> studentIds, LocalDate today,
                              java.util.Set<Long> payers, Map<Long, BigDecimal> revenue) {
        if (studentIds.isEmpty()) {
            return;
        }
        for (Object[] row : queries.em().createQuery("""
                SELECT p.student.id, SUM(p.cashAmount) FROM Payment p
                WHERE p.status = :paid AND p.cashAmount > 0 AND p.paymentDate <= :today
                  AND p.student.id IN :ids
                GROUP BY p.student.id
                """, Object[].class)
            .setParameter("paid", PaymentStatus.PAID).setParameter("today", today)
            .setParameter("ids", studentIds).getResultList()) {
            Long id = (Long) row[0];
            payers.add(id);
            revenue.put(id, row[1] instanceof BigDecimal b ? b : BigDecimal.ZERO);
        }
    }

    private Map<String, String> metaFormNames(java.util.Collection<String> formIds) {
        List<String> ids = formIds.stream().filter(id -> !SourceCatalog.UNKNOWN.equals(id)).toList();
        Map<String, String> names = new HashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        queries.em().createQuery("SELECT f FROM MetaLeadForm f WHERE f.formId IN :ids", MetaLeadForm.class)
            .setParameter("ids", ids).getResultList()
            .forEach(form -> names.put(form.getFormId(), form.getName()));
        return names;
    }

    private String label(SourceGroupBy g, String key, Map<String, String> formNames) {
        if (g == SourceGroupBy.META_FORM) {
            if (SourceCatalog.UNKNOWN.equals(key)) {
                return messages.get("analytics.metaForm.none");
            }
            return Objects.requireNonNullElse(formNames.get(key), key);
        }
        return messages.getOrDefault("source." + key, key);
    }

    private static SourceGroupBy parseGroupBy(String raw) {
        if (raw == null || raw.isBlank()) {
            return SourceGroupBy.SOURCE;
        }
        try {
            return SourceGroupBy.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw CodedException.badRequest("analytics.sources.groupBy.invalid", raw);
        }
    }

    private static <T> Comparator<T> unknownLast(Function<T, String> key, Comparator<T> then) {
        return Comparator.<T, Boolean>comparing(r -> SourceCatalog.UNKNOWN.equals(key.apply(r))).thenComparing(then);
    }

    private static final class Acc {
        long leads;
        long visited;
        long converted;
        long firstPayments;
        BigDecimal revenue = BigDecimal.ZERO;

        void add(boolean isVisited, boolean isConverted, boolean isPaid, BigDecimal amount) {
            leads++;
            if (isVisited) {
                visited++;
            }
            if (isConverted) {
                converted++;
            }
            if (isPaid) {
                firstPayments++;
            }
            revenue = revenue.add(amount);
        }

        SourceRow row(String key, String label) {
            return new SourceRow(key, label, leads, visited, converted, firstPayments, revenue,
                Ratios.percent(firstPayments, leads));
        }
    }
}
