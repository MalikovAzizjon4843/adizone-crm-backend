package com.crm.service;

import com.crm.config.Messages;
import com.crm.dto.request.LeadBulkStatusRequest;
import com.crm.dto.response.LeadBulkStatusResponse;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.LeadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Lidlarni ommaviy boshqa bosqichga o'tkazish — {@code POST /api/leads/bulk-status} (sotuv rollari; SALES_MANAGER
 * faqat o'z lidlarini — {@link LeadScope}, begonasi {@code failed: lead.notFound}).
 *
 * <p>Yangi mantiq YO'Q: har lid uchun {@link LeadService#updateStatus} (Spring proxy — har biri O'Z tranzaksiyasida
 * va o'z STATUS_CHANGE audit yozuvida): rad etish sababi, summa, vazifa majburiyligi, yopilganda vazifalar bekor,
 * tarix. Shu sababli metod {@code @Transactional} EMAS — bittasining xatosi qolganlarini to'xtatmaydi.
 *
 * <p>So'rov darajasidagi xatolar (hech bir lid tegilmaydi): ro'yxat hajmi, noma'lum/nofaol bosqich, konvert bosqichi,
 * rad etish sababi yo'q / nofaol / izoh majburiy / boshqa voronkaniki, manzil voronkasi rolga ko'rinmaydi (403).
 *
 * <p>V101: boshqa voronka bosqichiga o'tkazish = voronkalararo ko'chirish (har lid auditida {@code pipeline} o'zgarishi).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeadBulkStatusService {

    public static final int MAX_LEADS = 200;

    private final LeadService leadService;
    private final LeadStageService leadStageService;
    private final LeadRejectReasonService leadRejectReasonService;
    private final LeadRepository leadRepository;
    private final LeadAccessService leadAccessService;
    private final Messages messages;

    public LeadBulkStatusResponse bulkStatus(LeadBulkStatusRequest request) {
        List<Long> ids = request == null || request.getLeadIds() == null ? List.of()
            : new ArrayList<>(new LinkedHashSet<>(request.getLeadIds().stream().filter(Objects::nonNull).toList()));
        if (ids.isEmpty() || ids.size() > MAX_LEADS) {
            throw CodedException.badRequest("lead.bulkStatus.size", MAX_LEADS);
        }
        String status = leadStageService.requireActiveCode(request.getStatus());
        if (leadStageService.isConverted(status)) {
            throw new BadRequestException(messages.get("lead.status.convertedManually"));
        }
        // V101: boshqa voronkaga ommaviy ko'chirish ham shu yerda; manzil voronkasi rolga ko'rinmasa — 403 (bitta)
        leadAccessService.assertCanUseStage(status);
        LeadRejectInput reject = LeadRejectInput.of(request.getRejectReasonId(), request.getRejectComment());
        if (leadStageService.isRejected(status)) {
            // Butun so'rov uchun bir marta — 200 ta bir xil "failed" o'rniga bitta 400
            leadRejectReasonService.resolve(reject, true, leadStageService.pipelineIdOf(status));
        }

        Map<Long, String> currentStatus = new HashMap<>();
        leadRepository.findAllById(ids).forEach(l -> currentStatus.put(l.getId(), l.getStatus()));

        int updated = 0;
        int skipped = 0;
        List<LeadBulkStatusResponse.Failed> failed = new ArrayList<>();
        for (Long leadId : ids) {
            if (!currentStatus.containsKey(leadId)) {
                failed.add(new LeadBulkStatusResponse.Failed(leadId, "lead.notFound"));
                continue;
            }
            if (status.equals(currentStatus.get(leadId))) {
                skipped++;                                    // allaqachon shu bosqichda — tarix/audit yozilmaydi
                continue;
            }
            try {
                leadService.updateStatus(leadId, status, request.getAmount(), null, reject, true);
                updated++;
            } catch (RuntimeException e) {
                log.warn("Ommaviy bosqich: lid {} → {} yiqildi: {}", leadId, status, e.getMessage());
                failed.add(new LeadBulkStatusResponse.Failed(leadId, reason(e)));
            }
        }
        return new LeadBulkStatusResponse(ids.size(), updated, skipped, failed);
    }

    private String reason(RuntimeException e) {
        if (e instanceof CodedException coded) {
            return coded.getCode();
        }
        if (e instanceof ResourceNotFoundException) {
            return "lead.notFound";
        }
        if (e instanceof BadRequestException && e.getMessage() != null) {
            if (e.getMessage().equals(messages.get("lead.amount.required"))) {
                return "lead.amount.required";
            }
            if (e.getMessage().equals(messages.get("lead.amount.negative"))) {
                return "lead.amount.negative";
            }
        }
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
