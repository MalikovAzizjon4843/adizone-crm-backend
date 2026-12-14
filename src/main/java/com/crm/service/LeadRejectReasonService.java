package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.dto.request.LeadRejectReasonRequest;
import com.crm.dto.response.LeadRejectReasonResponse;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.enums.UserRole;
import com.crm.exception.CodedException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

/**
 * Rad etish sabablari spravochnigi (V95) va lidni REJECTED ga o'tkazishdagi sabab/izoh tekshiruvi.
 *
 * <p>CRUD: o'qish — sotuv rollari (faqat faollar), {@code all = true} — faqat SUPER_ADMIN / ADMIN; yozish —
 * SUPER_ADMIN / ADMIN. Haqiqiy DELETE yo'q — {@code isActive = false}.
 */
@Service
@RequiredArgsConstructor
public class LeadRejectReasonService {

    /** {@code leads.reject_comment} / {@code lead_status_history.reject_comment} chegarasi (V95 CHECK). */
    public static final int COMMENT_MAX = 2000;

    private final LeadRejectReasonRepository repository;
    private final LeadAccessService leadAccessService;
    private final LeadStageService leadStageService;
    private final LeadRepository leadRepository;

    /** Tekshirilgan sabab va izoh. {@code reason} — calls ilovasidan sababsiz kelganda null. */
    public record Resolved(LeadRejectReason reason, String comment) {
    }

    @Transactional(readOnly = true)
    public List<LeadRejectReasonResponse> list(boolean all) {
        return list(all, null);
    }

    /** V101: {@code pipelineId} — shu voronkada tanlanadigan sabablar (voronkasizlari + shu voronkaniki). */
    @Transactional(readOnly = true)
    public List<LeadRejectReasonResponse> list(boolean all, Long pipelineId) {
        if (all) {
            UserRole role = leadAccessService.getCurrentUserOrThrow().getRole();
            if (role != UserRole.SUPER_ADMIN && role != UserRole.ADMIN) {
                throw CodedException.forbidden("leadRejectReason.allForbidden");
            }
        }
        // V103: TARGETOLOG — faqat sotuv voronkalari sabablari (Vakansiya/HR — yo'q); HR so'ralsa — 404
        boolean targetolog = com.crm.security.TargetologAccess.isCurrentUser();
        if (targetolog && pipelineId != null) {
            leadAccessService.requireVisiblePipeline(pipelineId);
        }
        List<LeadRejectReason> rows = all
            ? repository.findAllByOrderBySortOrderAscIdAsc()
            : repository.findByIsActiveTrueOrderBySortOrderAscIdAsc();
        return rows.stream()
            .filter(r -> !targetolog || r.getPipelineId() == null
                || leadStageService.pipeline(r.getPipelineId()).map(p -> p.visibleTo(UserRole.TARGETOLOG)).orElse(false))
            .filter(r -> pipelineId == null || r.getPipelineId() == null || pipelineId.equals(r.getPipelineId()))
            .map(LeadRejectReasonService::toResponse).toList();
    }

    /**
     * Qo'ng'iroqlar ilovasi (V102, {@code GET /api/calls/app/lead-reject-reasons}): faol sabablar — voronka sabablari va
     * voronkasizlar. Voronka: {@code leadId} berilsa — lid bosqichi voronkasi (yo'q lid — 404); aks holda
     * {@code pipelineIdOrCode} (noma'lum — 400 {@code leadPipeline.notFound}); ikkalasi ham yo'q — DEFAULT voronka
     * (eski ilova parametrsiz chaqiradi — HR sabablari chiqmasin). Default voronka ham yo'q — hammasi.
     */
    @Transactional(readOnly = true)
    public List<LeadRejectReasonResponse> listForCallsApp(Long leadId, String pipelineIdOrCode) {
        Long pipelineId;
        if (leadId != null) {
            String status = leadRepository.findById(leadId)
                .orElseThrow(() -> new ResourceNotFoundException("Lead", leadId))
                .getStatus();
            pipelineId = leadStageService.pipelineIdOf(status);
        } else if (pipelineIdOrCode != null && !pipelineIdOrCode.isBlank()) {
            pipelineId = leadStageService.requirePipeline(pipelineIdOrCode).id();
        } else {
            pipelineId = leadStageService.defaultPipelineId();
        }
        return repository.findByIsActiveTrueOrderBySortOrderAscIdAsc().stream()
            .filter(r -> pipelineId == null || r.getPipelineId() == null || pipelineId.equals(r.getPipelineId()))
            .map(LeadRejectReasonService::toResponse).toList();
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "LeadRejectReason",
        summary = "'Yangi rad etish sababi: ' + #result.name",
        entityId = "#result.id",
        label = "#result.name")
    public LeadRejectReasonResponse create(LeadRejectReasonRequest request) {
        if (request == null) {
            throw CodedException.badRequest("leadRejectReason.name.required");
        }
        Long pipelineId = request.getPipelineId() != null
            ? leadStageService.requirePipeline(request.getPipelineId()).id() : null;
        String name = requireName(request.getName(), null, pipelineId);
        LeadRejectReason saved = repository.save(LeadRejectReason.builder()
            .name(name)
            .requiresComment(Boolean.TRUE.equals(request.getRequiresComment()))
            .sortOrder(request.getSortOrder() != null
                ? requireSortOrder(request.getSortOrder())
                : repository.findMaxSortOrder() + 1)
            .isActive(request.getIsActive() == null || request.getIsActive())
            .pipelineId(pipelineId)
            .build());
        return toResponse(saved);
    }

    /** Qisman tahrir: berilmagan maydon o'zgarmaydi. {@code isActive = false} — "o'chirish". */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "LeadRejectReason",
        summary = "'Rad etish sababi tahrirlandi: ' + #result.name",
        entityId = "#result.id",
        label = "#result.name")
    public LeadRejectReasonResponse update(Long id, LeadRejectReasonRequest request) {
        LeadRejectReason reason = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("LeadRejectReason", id));
        if (request == null) {
            return toResponse(reason);
        }
        // V102: nom voronka ichida noyob — voronka o'zgarsa ham (nom berilmagan bo'lsa joriy nom) tekshiriladi
        Long targetPipeline = Boolean.TRUE.equals(request.getClearPipeline()) ? null
            : request.getPipelineId() != null ? leadStageService.requirePipeline(request.getPipelineId()).id()
            : reason.getPipelineId();
        boolean pipelineChanged = !java.util.Objects.equals(targetPipeline, reason.getPipelineId());
        if (request.getName() != null || pipelineChanged) {
            String name = requireName(request.getName() != null ? request.getName() : reason.getName(), id,
                targetPipeline);
            if (!name.equals(reason.getName())) {
                AuditContext.change("name", reason.getName(), name);
                reason.setName(name);
            }
        }
        if (request.getRequiresComment() != null) {
            AuditContext.change("requiresComment", reason.getRequiresComment(), request.getRequiresComment());
            reason.setRequiresComment(request.getRequiresComment());
        }
        if (request.getSortOrder() != null) {
            reason.setSortOrder(requireSortOrder(request.getSortOrder()));
        }
        if (request.getIsActive() != null) {
            AuditContext.change("isActive", reason.getIsActive(), request.getIsActive());
            reason.setIsActive(request.getIsActive());
        }
        if (pipelineChanged) {
            AuditContext.change("pipelineId", reason.getPipelineId(), targetPipeline);
            reason.setPipelineId(targetPipeline);
        }
        return toResponse(repository.save(reason));
    }

    /**
     * REJECTED ga o'tishdagi sabab va izohni tekshiradi (hech narsa yozmaydi).
     *
     * <ul>
     *   <li>sabab yo'q: {@code required} — 400 {@code lead.rejectReason.required}; aks holda (qo'ng'iroqlar ilovasi)
     *       sababsiz o'tadi, izoh berilgan bo'lsa saqlanadi;</li>
     *   <li>noma'lum id — 400 {@code leadRejectReason.notFound}; nofaol — 400 {@code leadRejectReason.inactive};</li>
     *   <li>{@code requiresComment} va izoh bo'sh — 400 {@code lead.rejectComment.required};</li>
     *   <li>izoh {@value #COMMENT_MAX} belgidan uzun — 400 {@code lead.rejectComment.tooLong}.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public Resolved resolve(LeadRejectInput input, boolean required) {
        return resolve(input, required, null);
    }

    /**
     * {@link #resolve(LeadRejectInput, boolean)} + V101: sabab boshqa voronkaniki bo'lsa — 400
     * {@code leadRejectReason.pipelineMismatch} ({@code pipelineId} null — tekshirilmaydi).
     */
    @Transactional(readOnly = true)
    public Resolved resolve(LeadRejectInput input, boolean required, Long pipelineId) {
        LeadRejectInput in = input != null ? input : LeadRejectInput.NONE;
        String comment = trimToNull(in.comment());
        if (comment != null && comment.length() > COMMENT_MAX) {
            throw CodedException.badRequest("lead.rejectComment.tooLong", COMMENT_MAX);
        }
        if (in.reasonId() == null) {
            if (required) {
                throw CodedException.badRequest("lead.rejectReason.required");
            }
            return new Resolved(null, comment);
        }
        LeadRejectReason reason = repository.findById(in.reasonId())
            .orElseThrow(() -> CodedException.badRequest("leadRejectReason.notFound", in.reasonId()));
        if (!Boolean.TRUE.equals(reason.getIsActive())) {
            throw CodedException.badRequest("leadRejectReason.inactive", reason.getName());
        }
        if (pipelineId != null && reason.getPipelineId() != null && !pipelineId.equals(reason.getPipelineId())) {
            throw CodedException.badRequest("leadRejectReason.pipelineMismatch", reason.getName());
        }
        if (Boolean.TRUE.equals(reason.getRequiresComment()) && comment == null) {
            throw CodedException.badRequest("lead.rejectComment.required", reason.getName());
        }
        return new Resolved(reason, comment);
    }

    /**
     * Nom: bo'sh emas, {@link LeadRejectReason#NAME_MAX} gacha, va V102 dan beri <b>voronka ichida</b> noyob (registrsiz):
     * bir xil nom boshqa voronkada bo'lishi mumkin (HR "Boshqa" va sotuv "Boshqa"), lekin voronkasiz (NULL — hammasi
     * uchun) sabab har qaysi voronka bilan kesishadi — u holda takror.
     */
    private String requireName(String raw, Long excludeId, Long pipelineId) {
        String name = trimToNull(raw);
        if (name == null) {
            throw CodedException.badRequest("leadRejectReason.name.required");
        }
        name = name.replaceAll("\\s+", " ");
        if (name.length() > LeadRejectReason.NAME_MAX) {
            throw CodedException.badRequest("leadRejectReason.name.tooLong", LeadRejectReason.NAME_MAX);
        }
        String key = name.toLowerCase(Locale.ROOT);
        // Sabablar bir necha o'nta — butun ro'yxatni solishtirish arzon va nullable-parametrli so'rovsiz
        boolean duplicate = repository.findAll().stream()
            .filter(r -> excludeId == null || !excludeId.equals(r.getId()))
            .filter(r -> pipelineId == null || r.getPipelineId() == null || pipelineId.equals(r.getPipelineId()))
            .anyMatch(r -> r.getName() != null && r.getName().trim().toLowerCase(Locale.ROOT).equals(key));
        if (duplicate) {
            throw CodedException.badRequest("leadRejectReason.name.duplicate", name);
        }
        return name;
    }

    private static int requireSortOrder(int sortOrder) {
        if (sortOrder < 0) {
            throw CodedException.badRequest("leadRejectReason.sortOrder.invalid");
        }
        return sortOrder;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    public static LeadRejectReasonResponse toResponse(LeadRejectReason r) {
        return LeadRejectReasonResponse.builder()
            .id(r.getId())
            .name(r.getName())
            .requiresComment(r.getRequiresComment())
            .pipelineId(r.getPipelineId())
            .sortOrder(r.getSortOrder())
            .isActive(r.getIsActive())
            .createdAt(r.getCreatedAt())
            .build();
    }
}
