package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.dto.request.LeadFilter;
import com.crm.dto.response.UtmDtos;
import com.crm.entity.Lead;
import com.crm.entity.LeadPipeline;
import com.crm.entity.User;
import com.crm.entity.UtmLink;
import com.crm.exception.CodedException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.UtmLinkRepository;
import com.crm.util.UtmUrls;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * UTM havolalar (V101) — {@code /api/utm-links} (SA, ADMIN, SALES_HEAD) va lidlar filtri uchun
 * {@code GET /api/leads/utm-options}.
 *
 * <p>Havola: {@code baseUrl} + {@code utm_source/medium/campaign} (majburiy) + {@code utm_content} (kreativ nomi) +
 * {@code utm_term}. Bitta UTM to'plami — bitta havola (registrsiz, 400 {@code utmLink.duplicate}): lidlar soni shu
 * kalit bo'yicha aniq bo'lsin. Lidlar soni — barcha voronkalardagi lidlar, V102 dan beri {@code leadsSales} /
 * {@code leadsHr} bilan ajratilgan (sotuv hisobotlari esa {@code /api/analytics/leads-by-utm} da faqat
 * {@code counts_in_sales}).
 */
@Service
@RequiredArgsConstructor
public class UtmLinkService {

    private final UtmLinkRepository repository;
    private final LeadAccessService leadAccessService;
    private final LeadFilterSpecBuilder leadFilterSpecBuilder;
    private final LeadStageService leadStageService;

    @PersistenceContext
    private EntityManager em;

    /** {@code archived} null — hammasi; true / false — faqat arxivdagi / faol havolalar. */
    @Transactional(readOnly = true)
    public List<UtmDtos.UtmLinkResponse> list(Boolean archived) {
        List<UtmLink> links = archived == null
            ? repository.findAllByOrderByCreatedAtDescIdDesc()
            : repository.findByArchivedOrderByCreatedAtDescIdDesc(archived);
        Map<String, LeadCounts> counts = leadCounts();
        return links.stream().map(l -> toResponse(l, counts.getOrDefault(key(l), LeadCounts.ZERO))).toList();
    }

    @Transactional(readOnly = true)
    public UtmDtos.UtmLinkResponse get(Long id) {
        UtmLink link = require(id);
        return toResponse(link, leadCounts().getOrDefault(key(link), LeadCounts.ZERO));
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "UtmLink",
        summary = "'Yangi UTM havola: ' + #result.name()",
        entityId = "#result.id()",
        label = "#result.name()")
    public UtmDtos.UtmLinkResponse create(UtmDtos.UtmLinkRequest request) {
        if (request == null) {
            throw CodedException.badRequest("utmLink.name.required");
        }
        User current = leadAccessService.getCurrentUserOrThrow();
        UtmLink link = UtmLink.builder()
            .name(requireName(request.name()))
            .baseUrl(requireBaseUrl(request.baseUrl()))
            .utmSource(requireValue("utmSource", request.utmSource()))
            .utmMedium(requireValue("utmMedium", request.utmMedium()))
            .utmCampaign(requireValue("utmCampaign", request.utmCampaign()))
            .utmContent(optionalValue(request.utmContent()))
            .utmTerm(optionalValue(request.utmTerm()))
            .createdBy(current)
            .archived(Boolean.TRUE.equals(request.archived()))
            .build();
        requireUnique(link, null);
        UtmLink saved = repository.save(link);
        AuditContext.change("url", null, buildUrl(saved));
        return toResponse(saved, leadCounts().getOrDefault(key(saved), LeadCounts.ZERO));
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "UtmLink",
        summary = "'UTM havola tahrirlandi: ' + #result.name()",
        entityId = "#result.id()",
        label = "#result.name()")
    public UtmDtos.UtmLinkResponse update(Long id, UtmDtos.UtmLinkRequest request) {
        UtmLink link = require(id);
        if (request == null) {
            return toResponse(link, leadCounts().getOrDefault(key(link), LeadCounts.ZERO));
        }
        String before = buildUrl(link);
        if (request.name() != null) {
            String v = requireName(request.name());
            AuditContext.change("name", link.getName(), v);
            link.setName(v);
        }
        if (request.baseUrl() != null) {
            link.setBaseUrl(requireBaseUrl(request.baseUrl()));
        }
        if (request.utmSource() != null) {
            link.setUtmSource(requireValue("utmSource", request.utmSource()));
        }
        if (request.utmMedium() != null) {
            link.setUtmMedium(requireValue("utmMedium", request.utmMedium()));
        }
        if (request.utmCampaign() != null) {
            link.setUtmCampaign(requireValue("utmCampaign", request.utmCampaign()));
        }
        if (request.utmContent() != null) {
            link.setUtmContent(optionalValue(request.utmContent()));
        }
        if (request.utmTerm() != null) {
            link.setUtmTerm(optionalValue(request.utmTerm()));
        }
        if (request.archived() != null && !request.archived().equals(link.getArchived())) {
            AuditContext.change("archived", link.getArchived(), request.archived());
            link.setArchived(request.archived());
        }
        requireUnique(link, link.getId());
        String after = buildUrl(link);
        if (!after.equals(before)) {
            AuditContext.change("url", before, after);
        }
        UtmLink saved = repository.save(link);
        return toResponse(saved, leadCounts().getOrDefault(key(saved), LeadCounts.ZERO));
    }

    /**
     * Lidlar filtri uchun UTM qiymatlari, lid soni bilan (kamayish). Doira ({@link LeadScope}) va voronka
     * ({@code pipelineId}: standart — default, {@code all} — hammasi) — {@code GET /api/leads} bilan bir xil.
     * {@code withoutUtm} — UTM siz sayt lidlari ({@code source = WEBSITE}, Meta emas).
     */
    @Transactional(readOnly = true)
    public UtmDtos.UtmOptions options(String pipelineId) {
        LeadFilter pf = new LeadFilter();
        pf.setPipelineId(pipelineId);
        if (leadFilterSpecBuilder.pipelineExplicit(pf)) {
            leadFilterSpecBuilder.pipelineOf(pf).ifPresent(leadAccessService::requireVisiblePipeline);
        }
        Specification<Lead> base = leadAccessService.currentScope().toSpec();
        java.util.Optional<Long> pipeline = leadFilterSpecBuilder.pipelineOf(pf);
        if (pipeline.isPresent()) {
            base = base.and(leadFilterSpecBuilder.pipelineSpec(pipeline.get()));
        }
        Specification<Lead> spec = base;
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Long> nq = cb.createQuery(Long.class);
        Root<Lead> n = nq.from(Lead.class);
        nq.select(cb.count(n)).where(cb.and(
            cb.isNull(n.get("utmSource")), cb.isNull(n.get("utmCampaign")), cb.isNull(n.get("utmContent")),
            cb.isNull(n.get("metaLeadgenId")), cb.equal(cb.upper(n.get("source")), "WEBSITE"),
            spec.toPredicate(n, nq, cb)));
        long without = em.createQuery(nq).getSingleResult();
        return new UtmDtos.UtmOptions(options("utmSource", spec), options("utmMedium", spec),
            options("utmCampaign", spec), options("utmContent", spec), without);
    }

    private List<UtmDtos.Option> options(String attribute, Specification<Lead> spec) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Object[]> q = cb.createQuery(Object[].class);
        Root<Lead> l = q.from(Lead.class);
        q.multiselect(l.get(attribute), cb.count(l))
            .where(cb.and(cb.isNotNull(l.get(attribute)), spec.toPredicate(l, q, cb)))
            .groupBy(l.get(attribute));
        List<UtmDtos.Option> out = new ArrayList<>();
        for (Object[] r : em.createQuery(q).getResultList()) {
            out.add(new UtmDtos.Option((String) r[0], ((Number) r[1]).longValue()));
        }
        out.sort(Comparator.comparingLong(UtmDtos.Option::leads).reversed().thenComparing(UtmDtos.Option::value));
        return out;
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    /** UTM to'plami kaliti (registrsiz, null — bo'sh): lid va havolada bir xil. */
    static String key(String source, String medium, String campaign, String content, String term) {
        return String.join("\u0001", norm(source), norm(medium), norm(campaign), norm(content), norm(term));
    }

    private static String key(UtmLink l) {
        return key(l.getUtmSource(), l.getUtmMedium(), l.getUtmCampaign(), l.getUtmContent(), l.getUtmTerm());
    }

    private static String norm(String v) {
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Havola lidlari: {@code total} — barcha voronkalar; {@code sales} / {@code hr} — lid bosqichi voronkasi
     * {@code SALES} / {@code HR} (V102). Voronka bosqichdan aniqlanadi ({@link LeadStageService#pipelineIdOf}: noma'lum
     * eski kod — default voronka). Boshqa (admin yaratgan) voronkalar lidlari faqat {@code total} da.
     */
    record LeadCounts(long total, long sales, long hr) {

        static final LeadCounts ZERO = new LeadCounts(0, 0, 0);

        LeadCounts plus(LeadCounts o) {
            return new LeadCounts(total + o.total, sales + o.sales, hr + o.hr);
        }
    }

    /** UTM li lidlar soni kalit bo'yicha — bitta GROUP BY (havolalar va lidlar soni kichik), bosqich bilan. */
    private Map<String, LeadCounts> leadCounts() {
        Map<String, LeadCounts> out = new HashMap<>();
        // V103: TARGETOLOG — faqat sotuv voronkalari lidlari (HR soni 0, jami ham HR siz)
        boolean targetolog = com.crm.security.TargetologAccess.isCurrentUser();
        for (Object[] r : em.createQuery("""
                SELECT l.utmSource, l.utmMedium, l.utmCampaign, l.utmContent, l.utmTerm, l.status, COUNT(l) FROM Lead l
                WHERE l.utmSource IS NOT NULL
                GROUP BY l.utmSource, l.utmMedium, l.utmCampaign, l.utmContent, l.utmTerm, l.status
                """, Object[].class).getResultList()) {
            long n = ((Number) r[6]).longValue();
            java.util.Optional<LeadStageService.PipelineView> view =
                leadStageService.pipeline(leadStageService.pipelineIdOf((String) r[5]));
            if (targetolog && view.isPresent()
                && !view.get().visibleTo(com.crm.entity.enums.UserRole.TARGETOLOG)) {
                continue;
            }
            String pipeline = view.map(LeadStageService.PipelineView::code).orElse(null);
            LeadCounts c = new LeadCounts(n, LeadPipeline.SALES.equals(pipeline) ? n : 0,
                LeadPipeline.HR.equals(pipeline) ? n : 0);
            out.merge(key((String) r[0], (String) r[1], (String) r[2], (String) r[3], (String) r[4]),
                c, LeadCounts::plus);
        }
        return out;
    }

    private void requireUnique(UtmLink link, Long excludeId) {
        String k = key(link);
        boolean duplicate = repository.findAll().stream()
            .filter(o -> excludeId == null || !excludeId.equals(o.getId()))
            .anyMatch(o -> key(o).equals(k));
        if (duplicate) {
            throw CodedException.badRequest("utmLink.duplicate");
        }
    }

    private UtmLink require(Long id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("UtmLink", id));
    }

    public static String buildUrl(UtmLink l) {
        Map<String, String> utm = new LinkedHashMap<>();
        utm.put("utm_source", l.getUtmSource());
        utm.put("utm_medium", l.getUtmMedium());
        utm.put("utm_campaign", l.getUtmCampaign());
        utm.put("utm_content", l.getUtmContent());
        utm.put("utm_term", l.getUtmTerm());
        return UtmUrls.build(l.getBaseUrl(), utm);
    }

    private static UtmDtos.UtmLinkResponse toResponse(UtmLink l, LeadCounts leads) {
        User by = l.getCreatedBy();
        String byName = by != null
            ? (Objects.toString(by.getFirstName(), "") + " " + Objects.toString(by.getLastName(), "")).trim()
            : null;
        return new UtmDtos.UtmLinkResponse(l.getId(), l.getName(), l.getBaseUrl(), l.getUtmSource(), l.getUtmMedium(),
            l.getUtmCampaign(), l.getUtmContent(), l.getUtmTerm(), buildUrl(l), leads.total(), leads.sales(),
            leads.hr(),
            Boolean.TRUE.equals(l.getArchived()), by != null ? by.getId() : null, byName,
            l.getCreatedAt(), l.getUpdatedAt());
    }

    private static String requireName(String raw) {
        String v = UtmUrls.clean(raw, Integer.MAX_VALUE);
        if (v == null) {
            throw CodedException.badRequest("utmLink.name.required");
        }
        if (v.length() > UtmLink.NAME_MAX) {
            throw CodedException.badRequest("utmLink.name.tooLong", UtmLink.NAME_MAX);
        }
        return v;
    }

    private static String requireBaseUrl(String raw) {
        String v = raw != null ? raw.trim() : null;
        if (v == null || v.isEmpty()) {
            throw CodedException.badRequest("utmLink.baseUrl.required");
        }
        if (v.length() > 2048) {
            throw CodedException.badRequest("utmLink.baseUrl.invalid");
        }
        return UtmUrls.httpUrlOrNull(v, "utmLink.baseUrl.invalid");
    }

    private static String requireValue(String field, String raw) {
        String v = UtmUrls.clean(raw, Integer.MAX_VALUE);
        if (v == null) {
            throw CodedException.badRequest("utmLink.value.required", field);
        }
        if (v.length() > 255) {
            throw CodedException.badRequest("utmLink.value.tooLong", field, 255);
        }
        return v;
    }

    /** Bo'sh matn — tozalash (null). */
    private static String optionalValue(String raw) {
        String v = UtmUrls.clean(raw, Integer.MAX_VALUE);
        if (v != null && v.length() > 255) {
            throw CodedException.badRequest("utmLink.value.tooLong", "utm", 255);
        }
        return v;
    }
}
