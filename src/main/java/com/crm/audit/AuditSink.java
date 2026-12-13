package com.crm.audit;

import com.crm.entity.AuditLog;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Tayyor audit yozuvining yagona kirish nuqtasi ({@link AuditAspect}, servislar).
 *
 * <p>HTTP so'rov ichida ({@link HttpAuditScope} ochiq) — yozuv so'rov oxirigacha ushlanadi va
 * {@link HttpAuditFilter} uni HTTP maydonlari bilan saqlaydi (bitta so'rov — bitta yoki bir nechta ANNOTATION
 * yozuvi, alohida HTTP yozuvisiz). So'rovdan tashqarida — darhol {@link AuditRecorder} (async, REQUIRES_NEW).
 */
@Component
@RequiredArgsConstructor
public class AuditSink {

    private final AuditRecorder auditRecorder;

    public void submit(AuditLog draft) {
        if (draft == null) {
            return;
        }
        if (draft.getSource() == null) {
            draft.setSource(AuditSource.ANNOTATION);
        }
        if (draft.getModule() == null) {
            draft.setModule(AuditModules.fromEntityType(draft.getEntityType()));
        }
        HttpAuditScope scope = HttpAuditScope.current();
        if (scope != null) {
            scope.add(draft);
            return;
        }
        auditRecorder.record(draft);
    }
}
