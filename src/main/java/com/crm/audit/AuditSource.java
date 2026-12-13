package com.crm.audit;

/**
 * {@code audit_logs.source} (V99). Ustun VARCHAR — enum emas, eski yozuvlarda NULL.
 *
 * <ul>
 *   <li>{@link #ANNOTATION} — {@code @Audited} servis amali (yoki servis o'zi yozgan yozuv, masalan LOGIN_FAILED).
 *       So'rov ichida bo'lsa, HTTP maydonlari (metod, yo'l, status, davomiylik, so'rov mazmuni) shu yozuvga qo'shiladi
 *       — alohida HTTP yozuvi yaratilmaydi.</li>
 *   <li>{@link #HTTP} — {@code @Audited} bo'lmagan so'rov: faqat {@link HttpAuditFilter} yozgan.</li>
 * </ul>
 * NULL (V99 dan oldingi yozuv) — ANNOTATION deb hisoblanadi: o'sha paytda faqat annotatsiya yozardi.
 */
public final class AuditSource {

    public static final String ANNOTATION = "ANNOTATION";
    public static final String HTTP = "HTTP";

    private AuditSource() {
    }

    /** NULL → ANNOTATION. */
    public static String effective(String source) {
        return source == null || source.isBlank() ? ANNOTATION : source;
    }
}
