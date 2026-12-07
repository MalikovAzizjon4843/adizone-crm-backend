package com.crm.dto.response;

import java.util.List;

/**
 * Ommaviy bosqich o'zgartirish natijasi: {@code requested} — takrorsiz lidlar soni, {@code updated} — o'tkazilgan,
 * {@code skipped} — allaqachon shu bosqichda bo'lgani (tegilmagan), {@code failed} — yiqilganlari sababi bilan
 * ({@code lead.notFound}, {@code lead.task.required}, {@code lead.amount.required} va h.k.).
 */
public record LeadBulkStatusResponse(int requested, int updated, int skipped, List<Failed> failed) {

    public record Failed(Long leadId, String reason) {
    }
}
