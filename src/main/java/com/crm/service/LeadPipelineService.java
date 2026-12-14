package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.dto.request.LeadPipelineRequest;
import com.crm.dto.response.LeadPipelineResponse;
import com.crm.entity.Lead;
import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadStage;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadStageRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Voronkalar (V101): {@code GET /api/lead-pipelines} — rolga ko'rinadiganlari, bosqichlari va lid sonlari bilan;
 * yaratish / tahrirlash — SUPER_ADMIN, ADMIN. HAQIQIY DELETE YO'Q ({@code active = false}).
 *
 * <p>Kesh {@link LeadStageService} da (bosqich → voronka bitta suratda): har yozuvdan keyin
 * {@link LeadStageService#invalidate()}.
 */
@Service
@RequiredArgsConstructor
public class LeadPipelineService {

    /** Voronkani ko'ra oladigan rollar — lidlarga ruxsati bor rollar. */
    private static final Set<UserRole> PIPELINE_ROLES =
        EnumSet.of(UserRole.SUPER_ADMIN, UserRole.ADMIN, UserRole.SALES_HEAD, UserRole.SALES_MANAGER);

    private final LeadPipelineRepository repository;
    private final LeadStageRepository stageRepository;
    private final LeadStageService leadStageService;
    private final LeadAccessService leadAccessService;

    @PersistenceContext
    private EntityManager em;

    /**
     * Joriy foydalanuvchiga ko'rinadigan voronkalar ({@code visible_roles}; SUPER_ADMIN — hammasi). {@code all} —
     * nofaollari ham (faqat SA/ADMIN, aks holda 403 {@code leadPipeline.allForbidden}). Lid sonlari — doira bo'yicha.
     */
    @Transactional(readOnly = true)
    public List<LeadPipelineResponse> list(boolean all) {
        User user = leadAccessService.getCurrentUserOrThrow();
        UserRole role = user.getRole();
        if (all && role != UserRole.SUPER_ADMIN && role != UserRole.ADMIN) {
            throw CodedException.forbidden("leadPipeline.allForbidden");
        }
        LeadScope scope = leadAccessService.currentScope();
        Map<String, Long> counts = countByStatus(scope.toSpec());
        Map<Long, List<LeadStage>> stagesByPipeline = new HashMap<>();
        Long def = leadStageService.defaultPipelineId();
        for (LeadStage st : stageRepository.findAllByOrderBySortOrderAscIdAsc()) {
            stagesByPipeline.computeIfAbsent(st.getPipelineId() != null ? st.getPipelineId() : def,
                k -> new ArrayList<>()).add(st);
        }
        List<LeadPipelineResponse> out = new ArrayList<>();
        for (LeadStageService.PipelineView p : leadStageService.pipelines()) {
            if (!p.visibleTo(role) || (!all && !p.active())) {
                continue;
            }
            List<LeadPipelineResponse.Stage> stages = new ArrayList<>();
            long total = 0;
            for (LeadStage st : stagesByPipeline.getOrDefault(p.id(), List.of())) {
                long n = counts.getOrDefault(st.getCode(), 0L);
                total += n;
                stages.add(LeadPipelineResponse.Stage.builder()
                    .id(st.getId()).code(st.getCode()).name(leadStageService.label(st.getCode()))
                    .color(st.getColor()).sortOrder(st.getSortOrder()).kind(st.getKind()).category(st.getCategory())
                    .isActive(st.getIsActive()).requiresTask(st.getRequiresTask())
                    .showOnBoard(!Boolean.FALSE.equals(st.getShowOnBoard())).leads(n).build());
            }
            // Default voronka: bosqichi o'chirilgan eski kodlar ham shu yerda sanaladi (ro'yxat filtri bilan bir xil)
            if (Objects.equals(p.id(), def)) {
                Set<String> known = leadStageService.orderedCodes().stream().collect(Collectors.toSet());
                total += counts.entrySet().stream().filter(e -> !known.contains(e.getKey()))
                    .mapToLong(Map.Entry::getValue).sum();
            }
            out.add(toResponse(p, stages, total));
        }
        return out;
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "LeadPipeline",
        summary = "'Yangi voronka: ' + #result.nameUz",
        entityId = "#result.id",
        label = "#result.nameUz")
    public LeadPipelineResponse create(LeadPipelineRequest request) {
        if (request == null) {
            throw CodedException.badRequest("leadPipeline.code.invalid", "");
        }
        String code = requireCode(request.getCode());
        if (repository.existsByCode(code)) {
            throw CodedException.badRequest("leadPipeline.code.duplicate", code);
        }
        LeadPipeline p = LeadPipeline.builder()
            .code(code)
            .nameUz(requireName(request.getNameUz()))
            .nameRu(requireName(request.getNameRu()))
            .nameEn(requireName(request.getNameEn()))
            .sortOrder(request.getSortOrder() != null ? requireSortOrder(request.getSortOrder())
                : repository.findMaxSortOrder() + 1)
            .isDefault(false)
            .active(request.getActive() == null || request.getActive())
            .countsInSales(request.getCountsInSales() == null || request.getCountsInSales())
            .visibleRoles(rolesOrDefault(request.getVisibleRoles()))
            .build();
        LeadPipeline saved = repository.save(p);
        if (Boolean.TRUE.equals(request.getIsDefault())) {
            makeDefault(saved);
        }
        AuditContext.change("code", null, saved.getCode());
        AuditContext.change("countsInSales", null, saved.getCountsInSales());
        AuditContext.change("visibleRoles", null, saved.getVisibleRoles());
        leadStageService.invalidate();
        return single(saved);
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "LeadPipeline",
        summary = "'Voronka tahrirlandi: ' + #result.nameUz",
        entityId = "#result.id",
        label = "#result.nameUz")
    public LeadPipelineResponse update(Long id, LeadPipelineRequest request) {
        LeadPipeline p = repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("LeadPipeline", id));
        if (request == null) {
            return single(p);
        }
        if (request.getNameUz() != null) {
            String v = requireName(request.getNameUz());
            AuditContext.change("nameUz", p.getNameUz(), v);
            p.setNameUz(v);
        }
        if (request.getNameRu() != null) {
            p.setNameRu(requireName(request.getNameRu()));
        }
        if (request.getNameEn() != null) {
            p.setNameEn(requireName(request.getNameEn()));
        }
        if (request.getSortOrder() != null) {
            p.setSortOrder(requireSortOrder(request.getSortOrder()));
        }
        if (request.getActive() != null && !request.getActive().equals(p.getActive())) {
            if (!request.getActive() && Boolean.TRUE.equals(p.getIsDefault())) {
                throw CodedException.badRequest("leadPipeline.default.deactivate");
            }
            AuditContext.change("active", p.getActive(), request.getActive());
            p.setActive(request.getActive());
        }
        if (request.getCountsInSales() != null && !request.getCountsInSales().equals(p.getCountsInSales())) {
            AuditContext.change("countsInSales", p.getCountsInSales(), request.getCountsInSales());
            p.setCountsInSales(request.getCountsInSales());
        }
        if (request.getVisibleRoles() != null) {
            String roles = rolesOrDefault(request.getVisibleRoles());
            AuditContext.change("visibleRoles", p.getVisibleRoles(), roles);
            p.setVisibleRoles(roles);
        }
        if (request.getIsDefault() != null && !request.getIsDefault().equals(p.getIsDefault())) {
            if (!request.getIsDefault()) {
                // Default'siz qolib bo'lmaydi — boshqasini default qiling
                throw CodedException.badRequest("leadPipeline.default.required");
            }
            AuditContext.change("isDefault", false, true);
            makeDefault(p);
        }
        LeadPipeline saved = repository.save(p);
        leadStageService.invalidate();
        return single(saved);
    }

    // ── yordamchilar ────────────────────────────────────────────────────

    private void makeDefault(LeadPipeline target) {
        if (!Boolean.TRUE.equals(target.getActive())) {
            throw CodedException.badRequest("leadPipeline.default.deactivate");
        }
        for (LeadPipeline other : repository.findAll()) {
            if (!other.getId().equals(target.getId()) && Boolean.TRUE.equals(other.getIsDefault())) {
                other.setIsDefault(false);
                repository.saveAndFlush(other);    // partial unique indeks — avval eskisi tushsin
            }
        }
        target.setIsDefault(true);
        repository.save(target);
    }

    private LeadPipelineResponse single(LeadPipeline p) {
        leadStageService.invalidate();
        LeadStageService.PipelineView view = leadStageService.requirePipeline(p.getId());
        Long def = leadStageService.defaultPipelineId();
        List<LeadPipelineResponse.Stage> stages = stageRepository.findAllByOrderBySortOrderAscIdAsc().stream()
            .filter(st -> Objects.equals(st.getPipelineId() != null ? st.getPipelineId() : def, p.getId()))
            .map(st -> LeadPipelineResponse.Stage.builder()
                .id(st.getId()).code(st.getCode()).name(leadStageService.label(st.getCode())).color(st.getColor())
                .sortOrder(st.getSortOrder()).kind(st.getKind()).category(st.getCategory()).isActive(st.getIsActive())
                .requiresTask(st.getRequiresTask()).build())
            .toList();
        return toResponse(view, stages, 0);
    }

    private static LeadPipelineResponse toResponse(LeadStageService.PipelineView p,
                                                   List<LeadPipelineResponse.Stage> stages, long leads) {
        return LeadPipelineResponse.builder()
            .id(p.id()).code(p.code()).name(p.label()).nameUz(p.nameUz()).nameRu(p.nameRu()).nameEn(p.nameEn())
            .sortOrder(p.sortOrder()).isDefault(p.isDefault()).active(p.active()).countsInSales(p.countsInSales())
            .visibleRoles(p.visibleRoles().stream().map(Enum::name).sorted().toList())
            .leads(leads).stages(stages).build();
    }

    private Map<String, Long> countByStatus(Specification<Lead> spec) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Lead> root = cq.from(Lead.class);
        cq.multiselect(root.get("status"), cb.count(root));
        Predicate where = spec.toPredicate(root, cq, cb);
        if (where != null) {
            cq.where(where);
        }
        cq.groupBy(root.get("status"));
        Map<String, Long> out = new HashMap<>();
        for (Object[] row : em.createQuery(cq).getResultList()) {
            if (row[0] != null) {
                out.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }
        return out;
    }

    private static String requireCode(String raw) {
        String code = raw != null ? raw.trim().toUpperCase(Locale.ROOT) : "";
        if (!code.matches("[A-Z][A-Z0-9_]{1,49}")) {
            throw CodedException.badRequest("leadPipeline.code.invalid", raw != null ? raw : "");
        }
        return code;
    }

    private static String requireName(String raw) {
        String v = raw != null ? raw.trim() : "";
        if (v.isEmpty() || v.length() > 100) {
            throw CodedException.badRequest("leadPipeline.name.invalid");
        }
        return v;
    }

    private static int requireSortOrder(int sortOrder) {
        if (sortOrder < 0) {
            throw CodedException.badRequest("leadPipeline.sortOrder.invalid");
        }
        return sortOrder;
    }

    /** Faqat lid rollari; noma'lum rol — 400 {@code leadPipeline.role.invalid}; bo'sh — standart sotuv rollari. */
    private static String rolesOrDefault(List<String> raw) {
        Set<UserRole> roles = EnumSet.noneOf(UserRole.class);
        if (raw != null) {
            for (String r : raw) {
                if (r == null || r.isBlank()) {
                    continue;
                }
                UserRole role;
                try {
                    role = UserRole.valueOf(r.trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw CodedException.badRequest("leadPipeline.role.invalid", r);
                }
                if (!PIPELINE_ROLES.contains(role)) {
                    throw CodedException.badRequest("leadPipeline.role.invalid", r);
                }
                roles.add(role);
            }
        }
        if (roles.isEmpty()) {
            return LeadPipeline.DEFAULT_VISIBLE_ROLES;
        }
        roles.add(UserRole.SUPER_ADMIN);
        return PIPELINE_ROLES.stream().filter(roles::contains).map(Enum::name).collect(Collectors.joining(","));
    }
}
