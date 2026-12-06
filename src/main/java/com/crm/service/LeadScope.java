package com.crm.service;

import com.crm.entity.Lead;
import org.springframework.data.jpa.domain.Specification;

/**
 * Lidlarni ko'rish doirasi — qoida BITTA joyda ({@link LeadAccessService#currentScope()} yaratadi).
 *
 * <ul>
 *   <li>{@link #all()} — SUPER_ADMIN, ADMIN, SALES_HEAD: cheklovsiz;</li>
 *   <li>{@link #own(Long, boolean)} — SALES_MANAGER: {@code assignedUser = o'zi}; {@code includeUnassigned}
 *       ({@code app.leads.sales-see-unassigned}) bo'lsa biriktirilmagan lidlar ham.</li>
 * </ul>
 *
 * <p>Ro'yxat, kanban hisoblagichlari, vazifasiz lidlar, eksport va global qidiruv — {@link #toSpec()} ni so'rovga
 * qo'shadi; bitta lidga murojaat (karta, lenta, izoh, bosqich, qo'ng'iroqlar) — {@link #permits(Lead)}.
 */
public record LeadScope(Long userId, boolean includeUnassigned) {

    private static final LeadScope ALL = new LeadScope(null, true);

    public static LeadScope all() {
        return ALL;
    }

    public static LeadScope own(Long userId, boolean includeUnassigned) {
        if (userId == null) {
            throw new IllegalArgumentException("userId majburiy");
        }
        return new LeadScope(userId, includeUnassigned);
    }

    public boolean isAll() {
        return userId == null;
    }

    public boolean isRestricted() {
        return userId != null;
    }

    public boolean permits(Lead lead) {
        if (isAll()) {
            return true;
        }
        Long ownerId = lead.getAssignedUser() != null ? lead.getAssignedUser().getId() : null;
        return ownerId == null ? includeUnassigned : ownerId.equals(userId);
    }

    /** To'liq huquqda — shartsiz (conjunction), aks holda {@code assigned_user_id = userId [OR IS NULL]}. */
    public Specification<Lead> toSpec() {
        if (isAll()) {
            return (root, query, cb) -> cb.conjunction();
        }
        Long owner = userId;
        boolean unassigned = includeUnassigned;
        return (root, query, cb) -> {
            var mine = cb.equal(root.get("assignedUser").get("id"), owner);
            return unassigned ? cb.or(mine, cb.isNull(root.get("assignedUser"))) : mine;
        };
    }
}
