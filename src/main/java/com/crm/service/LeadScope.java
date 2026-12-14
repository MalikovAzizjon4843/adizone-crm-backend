package com.crm.service;

import com.crm.entity.Lead;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;
import java.util.Set;

/**
 * Lidlarni ko'rish doirasi — qoida BITTA joyda ({@link LeadAccessService#currentScope()} yaratadi).
 *
 * <ul>
 *   <li>{@link #all()} — SUPER_ADMIN, ADMIN, SALES_HEAD: cheklovsiz;</li>
 *   <li>{@link #own(Long, boolean)} — SALES_MANAGER: {@code assignedUser = o'zi}; {@code includeUnassigned}
 *       ({@code app.leads.sales-see-unassigned}) bo'lsa biriktirilmagan lidlar ham.</li>
 *   <li>{@code hiddenStatuses} (V101) — rolga ko'rinmaydigan voronkalar ({@code lead_pipelines.visible_roles})
 *       bosqich kodlari: shu bosqichdagi lidlar doiradan butunlay chiqadi (ro'yxat, kanban, karta — 404, qidiruv).</li>
 * </ul>
 *
 * <p>Ro'yxat, kanban hisoblagichlari, vazifasiz lidlar, eksport va global qidiruv — {@link #toSpec()} ni so'rovga
 * qo'shadi; bitta lidga murojaat (karta, lenta, izoh, bosqich, qo'ng'iroqlar) — {@link #permits(Lead)}.
 */
public record LeadScope(Long userId, boolean includeUnassigned, Set<String> hiddenStatuses) {

    private static final LeadScope ALL = new LeadScope(null, true, Set.of());

    public LeadScope {
        hiddenStatuses = hiddenStatuses == null ? Set.of() : Set.copyOf(hiddenStatuses);
    }

    public LeadScope(Long userId, boolean includeUnassigned) {
        this(userId, includeUnassigned, Set.of());
    }

    public static LeadScope all() {
        return ALL;
    }

    public static LeadScope own(Long userId, boolean includeUnassigned) {
        if (userId == null) {
            throw new IllegalArgumentException("userId majburiy");
        }
        return new LeadScope(userId, includeUnassigned, Set.of());
    }

    /** Shu doira + ko'rinmaydigan voronka bosqichlari. */
    public LeadScope hiding(Set<String> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return this;
        }
        return new LeadScope(userId, includeUnassigned, statuses);
    }

    public boolean isAll() {
        return userId == null;
    }

    public boolean isRestricted() {
        return userId != null;
    }

    /** Biror voronka yashirilganmi — kanban tez yo'li (filtrsiz GROUP BY) faqat yashirilgani yo'q bo'lsa. */
    public boolean hidesPipelines() {
        return !hiddenStatuses.isEmpty();
    }

    public boolean permits(Lead lead) {
        if (lead.getStatus() != null && hiddenStatuses.contains(lead.getStatus())) {
            return false;
        }
        if (isAll()) {
            return true;
        }
        Long ownerId = lead.getAssignedUser() != null ? lead.getAssignedUser().getId() : null;
        return ownerId == null ? includeUnassigned : ownerId.equals(userId);
    }

    /** Shu bosqichdagi lid doirada bo'lishi mumkinmi (voronka ko'rinishi) — ko'chirish manzilini tekshirish uchun. */
    public boolean permitsStatus(String status) {
        return status == null || !hiddenStatuses.contains(status);
    }

    /**
     * To'liq huquqda — shartsiz (conjunction), aks holda {@code assigned_user_id = userId [OR IS NULL]};
     * yashirin voronkalar bo'lsa — {@code AND status NOT IN (...)}.
     */
    public Specification<Lead> toSpec() {
        List<String> hidden = List.copyOf(hiddenStatuses);
        Specification<Lead> pipelines = (root, query, cb) -> hidden.isEmpty()
            ? cb.conjunction()
            : cb.not(root.get("status").in(hidden));
        if (isAll()) {
            return pipelines;
        }
        Long owner = userId;
        boolean unassigned = includeUnassigned;
        Specification<Lead> own = (root, query, cb) -> {
            var mine = cb.equal(root.get("assignedUser").get("id"), owner);
            return unassigned ? cb.or(mine, cb.isNull(root.get("assignedUser"))) : mine;
        };
        return own.and(pipelines);
    }
}
