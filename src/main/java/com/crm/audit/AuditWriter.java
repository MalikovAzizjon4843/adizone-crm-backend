package com.crm.audit;

import com.crm.entity.AuditLog;
import com.crm.repository.AuditLogRepository;
import com.crm.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bitta audit yozuvini o'z tranzaksiyasida saqlaydi. Faqat {@link AuditRecorder} ning fon oqimlaridan chaqiriladi.
 *
 * <p>Har qanday xato yutiladi: audit yozilmagani uchun allaqachon bajarilgan amal buzilmasligi kerak.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuditWriter {

    private final AuditLogRepository auditLogRepository;
    private final UserRepository userRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void write(AuditLog draft) {
        try {
            // userId ni shu yerda aniqlaymiz — so'rov oqimida qo'shimcha SELECT bo'lmasin
            if (draft.getUserId() == null && draft.getUsername() != null) {
                userRepository.findByUsername(draft.getUsername())
                    .ifPresent(u -> draft.setUserId(u.getId()));
            }
            auditLogRepository.save(draft);
        } catch (Exception e) {
            log.error("Audit yozuvini saqlab bo'lmadi: action={} entity={} id={}",
                draft.getAction(), draft.getEntityType(), draft.getEntityId(), e);
        }
    }
}
