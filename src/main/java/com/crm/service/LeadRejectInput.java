package com.crm.service;

/**
 * Rad etish bosqichiga o'tishdagi sabab va izoh (V95). Ikkalasi ham ixtiyoriy shaklda keladi —
 * majburiyligini {@link LeadRejectReasonService#resolve} hal qiladi (CRM — majburiy, qo'ng'iroqlar ilovasi — yo'q).
 */
public record LeadRejectInput(Long reasonId, String comment) {

    public static final LeadRejectInput NONE = new LeadRejectInput(null, null);

    public static LeadRejectInput of(Long reasonId, String comment) {
        return reasonId == null && comment == null ? NONE : new LeadRejectInput(reasonId, comment);
    }

    public boolean hasReason() {
        return reasonId != null;
    }
}
