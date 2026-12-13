package com.crm.audit;

import com.crm.entity.AuditLog;

import java.util.ArrayList;
import java.util.List;

/**
 * Bitta HTTP so'rov davomida (oqim bo'yicha) shu so'rovda tayyorlangan {@code @Audited} yozuvlari.
 *
 * <p>{@link HttpAuditFilter} so'rov boshida ochadi, oxirida yopadi. Shu oraliqda {@link AuditSink} yozuvni darhol
 * saqlamaydi, balki shu yerga qo'yadi: so'rov tugagach filtr ularga HTTP maydonlarini (metod, yo'l, status,
 * davomiylik, so'rov mazmuni) qo'shib saqlaydi va ALOHIDA HTTP yozuvi yaratmaydi — dublikat bo'lmaydi.
 * Boshqa oqimdagi (async, scheduler) yozuvlar bu yerga tushmaydi — avvalgidek darhol saqlanadi.
 */
public final class HttpAuditScope {

    private static final ThreadLocal<HttpAuditScope> CURRENT = new ThreadLocal<>();

    private final List<AuditLog> drafts = new ArrayList<>();
    private boolean recordedDirectly;

    private HttpAuditScope() {
    }

    static HttpAuditScope open() {
        HttpAuditScope scope = new HttpAuditScope();
        CURRENT.set(scope);
        return scope;
    }

    static void close() {
        CURRENT.remove();
    }

    static HttpAuditScope current() {
        return CURRENT.get();
    }

    void add(AuditLog draft) {
        drafts.add(draft);
    }

    List<AuditLog> drafts() {
        return drafts;
    }

    /**
     * Amal o'z audit yozuvini to'g'ridan-to'g'ri (shu tranzaksiyada, atomar) saqladi — masalan lidni butunlay
     * o'chirish ({@code LEAD_DELETED}). Filtr bu so'rov uchun alohida HTTP yozuvi yaratmaydi (dublikat bo'lmasin).
     * So'rovdan tashqarida (scope yo'q) — hech narsa qilmaydi.
     */
    public static void markRecordedDirectly() {
        HttpAuditScope scope = CURRENT.get();
        if (scope != null) {
            scope.recordedDirectly = true;
        }
    }

    boolean recordedDirectly() {
        return recordedDirectly;
    }
}
