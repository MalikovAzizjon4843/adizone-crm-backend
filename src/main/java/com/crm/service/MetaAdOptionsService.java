package com.crm.service;

import com.crm.dto.response.MetaAdDtos;
import com.crm.entity.Lead;
import com.crm.entity.MetaAd;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/leads/ad-options} (V98): lidlar filtri uchun Meta reklamalari va kampaniyalari, lid soni bilan.
 * Doira — {@link LeadScope} (SALES_MANAGER faqat o'z lidlarini sanaydi), ro'yxat bilan bir xil. Nomlar lid
 * ustunlaridan, bo'lmasa {@code meta_ads} keshidan; thumbnail — keshdan.
 */
@Service
@RequiredArgsConstructor
public class MetaAdOptionsService {

    private final LeadAccessService leadAccessService;

    @PersistenceContext
    private EntityManager em;

    @Transactional(readOnly = true)
    public MetaAdDtos.AdOptions options() {
        Specification<Lead> scope = leadAccessService.visibleLeads();
        CriteriaBuilder cb = em.getCriteriaBuilder();

        // Reklamalar
        CriteriaQuery<Object[]> q = cb.createQuery(Object[].class);
        Root<Lead> l = q.from(Lead.class);
        q.multiselect(l.get("metaAdId"), cb.greatest(l.<String>get("metaAdName")), cb.greatest(l.<String>get("metaAdsetId")),
                cb.greatest(l.<String>get("metaAdsetName")), cb.greatest(l.<String>get("metaCampaignId")),
                cb.greatest(l.<String>get("metaCampaignName")), cb.count(l))
            .where(and(cb, cb.isNotNull(l.get("metaAdId")), scope.toPredicate(l, q, cb)))
            .groupBy(l.get("metaAdId"));
        List<Object[]> adRows = em.createQuery(q).getResultList();

        Map<String, MetaAd> cache = new HashMap<>();
        List<String> adIds = adRows.stream().map(r -> (String) r[0]).toList();
        if (!adIds.isEmpty()) {
            em.createQuery("SELECT a FROM MetaAd a WHERE a.adId IN :ids", MetaAd.class)
                .setParameter("ids", adIds).getResultList().forEach(a -> cache.put(a.getAdId(), a));
        }
        List<MetaAdDtos.AdOption> ads = new ArrayList<>();
        Map<String, String> campaignNames = new HashMap<>();
        for (Object[] r : adRows) {
            MetaAd a = cache.get((String) r[0]);
            String campaignId = pick((String) r[4], a != null ? a.getCampaignId() : null);
            String campaignName = pick((String) r[5], a != null ? a.getCampaignName() : null);
            if (campaignId != null && campaignName != null) {
                campaignNames.putIfAbsent(campaignId, campaignName);
            }
            ads.add(new MetaAdDtos.AdOption((String) r[0], pick((String) r[1], a != null ? a.getAdName() : null),
                pick((String) r[2], a != null ? a.getAdsetId() : null),
                pick((String) r[3], a != null ? a.getAdsetName() : null), campaignId, campaignName,
                a != null ? a.getThumbnailUrl() : null, ((Number) r[6]).longValue()));
        }
        ads.sort(Comparator.comparingLong(MetaAdDtos.AdOption::leads).reversed()
            .thenComparing(MetaAdDtos.AdOption::adId));

        // Kampaniyalar
        CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
        Root<Lead> c = cq.from(Lead.class);
        cq.multiselect(c.get("metaCampaignId"), cb.greatest(c.<String>get("metaCampaignName")), cb.count(c))
            .where(and(cb, cb.isNotNull(c.get("metaCampaignId")), scope.toPredicate(c, cq, cb)))
            .groupBy(c.get("metaCampaignId"));
        List<MetaAdDtos.CampaignOption> campaigns = new ArrayList<>();
        for (Object[] r : em.createQuery(cq).getResultList()) {
            String id = (String) r[0];
            campaigns.add(new MetaAdDtos.CampaignOption(id, pick((String) r[1], campaignNames.get(id)),
                ((Number) r[2]).longValue()));
        }
        campaigns.sort(Comparator.comparingLong(MetaAdDtos.CampaignOption::leads).reversed()
            .thenComparing(MetaAdDtos.CampaignOption::campaignId));

        // Meta lidi, lekin reklamasiz (organik / ID si yo'q)
        CriteriaQuery<Long> nq = cb.createQuery(Long.class);
        Root<Lead> n = nq.from(Lead.class);
        nq.select(cb.count(n)).where(and(cb, cb.isNotNull(n.get("metaLeadgenId")), cb.isNull(n.get("metaAdId")),
            scope.toPredicate(n, nq, cb)));
        long withoutAd = em.createQuery(nq).getSingleResult();
        return new MetaAdDtos.AdOptions(ads, campaigns, withoutAd);
    }

    private static Predicate and(CriteriaBuilder cb, Predicate... parts) {
        return cb.and(java.util.Arrays.stream(parts).filter(java.util.Objects::nonNull).toArray(Predicate[]::new));
    }

    private static String pick(String a, String b) {
        return a != null && !a.isBlank() ? a : (b != null && !b.isBlank() ? b : null);
    }
}
