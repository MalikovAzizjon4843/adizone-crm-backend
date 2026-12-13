package com.crm.service;

import com.crm.config.MetaProperties;
import com.crm.dto.response.MetaAdDtos;
import com.crm.entity.Lead;
import com.crm.entity.MetaAd;
import com.crm.repository.LeadRepository;
import com.crm.repository.MetaAdRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Meta lidining reklama atributsiyasi (V98): qaysi reklama / to'plam / kampaniya orqali kelgani.
 *
 * <p><b>Manba.</b> {@code GET /{leadgen_id}?fields=ad_id,ad_name,adset_id,adset_name,campaign_id,campaign_name,
 * form_id,platform,is_organic}. Nomlar {@code ads_read} talab qiladi: ruxsat xatosida (10 / 2xx) ID lar alohida
 * so'raladi ({@code leads_retrieval} yetarli) yoki lidning xom JSON idan olinadi — status {@code IDS_ONLY}, nomlar
 * keyin backfill bilan.
 *
 * <p><b>Kesh.</b> {@code meta_ads} — reklama nomlari va thumbnail; nomi ma'lum reklama uchun Graph'ga borilmaydi.
 * Ruxsat yo'q natijasi {@code meta.attribution-negative-cache-hours} davomida eslab qolinadi.
 *
 * <p><b>Chidamlilik.</b> Chegaraga urilsa (4/17/32/613/80000+) — {@code backoff × 2^n} kutib qayta; tugamasa
 * {@link RateLimitedException} (backfill to'xtaydi va qolganini hisobotda ko'rsatadi). Webhook oqimida hech qanday xato
 * lid yaratilishiga ta'sir qilmaydi ({@link #attributeNewLead} hech qachon otmaydi).
 *
 * <p>Token va sirlar logga yozilmaydi: so'rovlar faqat {@link MetaGraphClient} orqali (token sarlavhada).
 */
@Slf4j
@Service
public class MetaAdAttributionService {

    public static final String FULL = "FULL";
    public static final String IDS_ONLY = "IDS_ONLY";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String ERROR = "ERROR";

    private static final int REPORT_ROWS = 100;

    private final MetaGraphClient graph;
    private final MetaProperties properties;
    private final LeadRepository leadRepository;
    private final MetaAdRepository adRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;

    public MetaAdAttributionService(MetaGraphClient graph, MetaProperties properties, LeadRepository leadRepository,
                                    MetaAdRepository adRepository, ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager) {
        this.graph = graph;
        this.properties = properties;
        this.leadRepository = leadRepository;
        this.adRepository = adRepository;
        this.objectMapper = objectMapper;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Chegara qayta urinishlardan keyin ham tugamadi. */
    public static class RateLimitedException extends RuntimeException {
        public RateLimitedException(String message) {
            super(message);
        }
    }

    /** Lid / Graph'dan ma'lum ID lar. */
    record Ids(String adId, String adsetId, String campaignId, String platform, Boolean organic) {
        static final Ids EMPTY = new Ids(null, null, null, null, null);

        static Ids of(JsonNode node) {
            if (node == null || node.isMissingNode() || node.isNull()) {
                return EMPTY;
            }
            return new Ids(text(node, "ad_id"), text(node, "adset_id"), text(node, "campaign_id"),
                text(node, "platform"), node.hasNonNull("is_organic") ? node.get("is_organic").asBoolean() : null);
        }

        Ids or(Ids other) {
            return new Ids(adId != null ? adId : other.adId, adsetId != null ? adsetId : other.adsetId,
                campaignId != null ? campaignId : other.campaignId, platform != null ? platform : other.platform,
                organic != null ? organic : other.organic);
        }
    }

    /** Natija: ID lar, nomlar (bo'lsa) va status. */
    record Attribution(Ids ids, String adName, String adsetName, String campaignName, String status, String message) {
    }

    /** Bitta yurish konteksti: dryRun'da kesh faqat xotirada. */
    private static final class Run {
        final boolean dryRun;
        final Map<String, MetaAd> memo = new HashMap<>();
        int graphCalls;
        int cacheHits;

        Run(boolean dryRun) {
            this.dryRun = dryRun;
        }
    }

    // ── Yangi lid (webhook oqimi) ───────────────────────────────────────

    /**
     * Lid yaratilgandan keyin (Graph tranzaksiyadan tashqarida). {@code leadNode} — {@code getLead} javobi (ID lar
     * shu yerdan). Hech qachon otmaydi: atributsiya bo'lmasa ham lid saqlangan.
     */
    public void attributeNewLead(String leadgenId, JsonNode leadNode) {
        if (leadgenId == null || leadgenId.isBlank()) {
            return;
        }
        try {
            Long leadId = tx.execute(s -> leadRepository.findByMetaLeadgenId(leadgenId).map(Lead::getId).orElse(null));
            if (leadId == null) {
                return;   // dublikat / HR / IGNORE — lid yaratilmagan
            }
            Run run = new Run(false);
            Attribution a = resolve(leadgenId, Ids.of(leadNode), run);
            apply(leadId, a);
            log.info("Meta: lid #{} atributsiyasi {} (ad={}, Graph so'rovlari {}, kesh {})", leadId, a.status(),
                a.ids().adId(), run.graphCalls, run.cacheHits);
        } catch (Exception e) {
            log.warn("Meta: lid {} atributsiyasi yozilmadi: {}", leadgenId, e.getMessage());
        }
    }

    // ── Backfill ─────────────────────────────────────────────────────────

    /**
     * Mavjud Meta lidlari ({@code meta_leadgen_id} bor) uchun atributlar. {@code onlyMissing} — FULL va NOT_FOUND
     * bo'lmaganlar; aks holda hammasi. Har lid o'z tranzaksiyasida yoziladi — bittasining xatosi qolganini to'xtatmaydi.
     */
    public MetaAdDtos.BackfillReport backfill(boolean dryRun, boolean onlyMissing, Integer limit) {
        int max = limit != null && limit > 0 ? limit : Math.max(properties.getAttributionBackfillLimit(), 1);
        List<Long> ids = tx.execute(s -> leadRepository.findMetaAttributionCandidates(!onlyMissing,
            org.springframework.data.domain.PageRequest.of(0, max)));
        long notAttemptedBefore = dryRun
            ? tx.execute(s -> leadRepository.countMetaAttributionNotAttempted(!onlyMissing)) : 0L;
        Run run = new Run(dryRun);
        List<MetaAdDtos.BackfillRow> rows = new ArrayList<>();
        int processed = 0;
        int processedFirstTime = 0;
        int updated = 0;
        int noPermission = 0;
        int notFound = 0;
        int errors = 0;
        boolean stopped = false;
        for (Long leadId : ids) {
            Lead lead = tx.execute(s -> leadRepository.findById(leadId).orElse(null));
            if (lead == null) {
                continue;
            }
            int callsBefore = run.graphCalls;
            Attribution a;
            try {
                Ids known = new Ids(lead.getMetaAdId(), lead.getMetaAdsetId(), lead.getMetaCampaignId(),
                    lead.getMetaPlatform(), lead.getMetaIsOrganic()).or(rawIds(lead.getMetaRawJson()));
                a = resolve(lead.getMetaLeadgenId(), known, run);
            } catch (RateLimitedException e) {
                stopped = true;
                log.warn("Meta backfill: so'rovlar chegarasi — {} lid qoldi", ids.size() - processed);
                break;
            } catch (Exception e) {
                a = new Attribution(Ids.EMPTY, null, null, null, ERROR, e.getMessage());
            }
            processed++;
            if (lead.getMetaAttributedAt() == null) {
                processedFirstTime++;
            }
            if (!dryRun && !ERROR.equals(a.status())) {
                apply(leadId, a);
            } else if (!dryRun) {
                markError(leadId);
            }
            String outcome = switch (a.status()) {
                case FULL -> "UPDATED";
                case IDS_ONLY -> "IDS_ONLY";
                case NOT_FOUND -> "NOT_FOUND";
                default -> "ERROR";
            };
            switch (outcome) {
                case "UPDATED" -> updated++;
                case "IDS_ONLY" -> noPermission++;
                case "NOT_FOUND" -> notFound++;
                default -> errors++;
            }
            if (rows.size() < REPORT_ROWS) {
                rows.add(new MetaAdDtos.BackfillRow(leadId, lead.getMetaLeadgenId(), outcome, a.ids().adId(),
                    a.adName(), a.campaignName(), a.message()));
            }
            if (run.graphCalls > callsBefore) {
                pause(properties.getAttributionRequestDelayMs());
            }
        }
        log.info("Meta backfill atributsiya (dryRun={}): {} / {} lid, to'liq {}, ruxsatsiz {}, topilmadi {}, xato {}, "
                + "Graph {}, kesh {}{}", dryRun, processed, ids.size(), updated, noPermission, notFound, errors,
            run.graphCalls, run.cacheHits, stopped ? ", CHEGARA — to'xtadi" : "");
        // remaining — onlyMissing shartiga mos va hali URINILMAGAN lidlar (avval: partiya ichidagi qoldiq, ya'ni
        // limit tugaganda doim 0 edi). Apply: yozilgandan keyin bazadan sanaladi (shu orada kelgan yangi lidlar ham).
        // dryRun: hech narsa yozilmagan — shu partiyadan keyin qoladiganlar (oldin urinilmagan − shu partiyada
        // birinchi marta ko'rilganlar).
        int remaining = (int) (dryRun
            ? Math.max(notAttemptedBefore - processedFirstTime, 0)
            : tx.execute(s -> leadRepository.countMetaAttributionNotAttempted(!onlyMissing)));
        return new MetaAdDtos.BackfillReport(dryRun, onlyMissing, ids.size(), processed, updated, noPermission,
            notFound, errors, run.graphCalls, run.cacheHits, stopped, remaining, rows);
    }

    // ── Ruxsatlar ────────────────────────────────────────────────────────

    private static final Map<String, String> REQUIRED = new LinkedHashMap<>();

    static {
        REQUIRED.put("leads_retrieval", "Lid ma'lumotlari va reklama ID lari (GET /{leadgen_id})");
        REQUIRED.put("pages_show_list", "Sahifa tokenini olish (GET /me/accounts)");
        REQUIRED.put("pages_read_engagement", "Sahifa obyektlarini o'qish (formalar, lidlar)");
        REQUIRED.put("pages_manage_ads", "Sahifa lid formalari va lidlari (Meta Lead Ads talabi)");
        REQUIRED.put("pages_manage_metadata", "Webhook obunasi (POST /{page}/subscribed_apps)");
        REQUIRED.put("ads_read", "Reklama / to'plam / kampaniya nomlari va creative rasmi");
    }

    /** System User tokenining ruxsatlari va integratsiya uchun kerakli ro'yxat bilan solishtirish. */
    public MetaAdDtos.Permissions permissions() {
        Map<String, String> granted = new HashMap<>();
        String error = null;
        boolean checked;
        try {
            for (JsonNode p : graph.getPermissions().path("data")) {
                granted.put(p.path("permission").asText(), p.path("status").asText());
            }
            checked = true;
        } catch (MetaApiException e) {
            checked = false;
            error = e.getMessage();
        }
        List<MetaAdDtos.Permission> out = new ArrayList<>();
        REQUIRED.forEach((perm, purpose) -> out.add(new MetaAdDtos.Permission(perm,
            granted.getOrDefault(perm, "missing"), true, purpose)));
        granted.forEach((perm, status) -> {
            if (!REQUIRED.containsKey(perm)) {
                out.add(new MetaAdDtos.Permission(perm, status, false, null));
            }
        });
        boolean leads = "granted".equals(granted.get("leads_retrieval"));
        boolean ads = "granted".equals(granted.get("ads_read"));
        return new MetaAdDtos.Permissions(checked, error, out, leads, ads);
    }

    // ── Hisob ────────────────────────────────────────────────────────────

    /**
     * ID lar va nomlar: (1) ma'lum reklama keshda nomi bilan — Graph'siz; (2) keshda yaqinda "ruxsat yo'q" — Graph'siz
     * IDS_ONLY; (3) aks holda Graph nomlar bilan, ruxsat yetmasa ID lar bilan.
     */
    Attribution resolve(String leadgenId, Ids known, Run run) {
        if (known.adId() != null) {
            MetaAd cached = cached(known.adId(), run);
            if (cached != null && cached.hasNames()) {
                run.cacheHits++;
                ensureThumbnail(cached, run);
                return fromAd(known, cached, FULL, null);
            }
            if (cached != null && MetaAd.NO_PERMISSION.equals(cached.getNamesStatus()) && recent(cached.getNamesCheckedAt())) {
                run.cacheHits++;
                return fromAd(known, cached, IDS_ONLY, "ads_read yo'q (kesh)");
            }
        }

        JsonNode node;
        try {
            node = call(() -> graph.getLeadAttribution(leadgenId, true), run);
        } catch (MetaApiException e) {
            if (e.isNotFound()) {
                return new Attribution(known, null, null, null, NOT_FOUND, e.getMessage());
            }
            if (!e.isPermission()) {
                return new Attribution(known, null, null, null, ERROR, e.getMessage());
            }
            // Nomlar uchun ruxsat yo'q — ID lar (xom JSON da bo'lmasa Graph'dan)
            Ids ids = known;
            if (ids.adId() == null && !Boolean.TRUE.equals(ids.organic())) {
                try {
                    ids = Ids.of(call(() -> graph.getLeadAttribution(leadgenId, false), run)).or(known);
                } catch (MetaApiException e2) {
                    if (e2.isNotFound()) {
                        return new Attribution(known, null, null, null, NOT_FOUND, e2.getMessage());
                    }
                    // ID lar ham o'qilmadi — borini saqlaymiz
                }
            }
            if (ids.adId() != null) {
                MetaAd ad = cached(ids.adId(), run);
                if (ad == null) {
                    ad = MetaAd.builder().adId(ids.adId()).build();
                }
                ad.setAdsetId(ad.getAdsetId() != null ? ad.getAdsetId() : ids.adsetId());
                ad.setCampaignId(ad.getCampaignId() != null ? ad.getCampaignId() : ids.campaignId());
                ad.setNamesStatus(MetaAd.NO_PERMISSION);
                ad.setNamesCheckedAt(LocalDateTime.now());
                save(ad, run);
            }
            return new Attribution(ids, null, null, null, IDS_ONLY, "ads_read yo'q — faqat ID lar");
        }

        Ids ids = Ids.of(node).or(known);
        String adName = text(node, "ad_name");
        String adsetName = text(node, "adset_name");
        String campaignName = text(node, "campaign_name");
        if (ids.adId() != null) {
            MetaAd ad = cached(ids.adId(), run);
            if (ad == null) {
                ad = MetaAd.builder().adId(ids.adId()).build();
            }
            ad.setAdName(adName);
            ad.setAdsetId(ids.adsetId());
            ad.setAdsetName(adsetName);
            ad.setCampaignId(ids.campaignId());
            ad.setCampaignName(campaignName);
            ad.setNamesStatus(MetaAd.OK);
            ad.setNamesCheckedAt(LocalDateTime.now());
            save(ad, run);
            ensureThumbnail(ad, run);
        }
        return new Attribution(ids, adName, adsetName, campaignName, FULL, null);
    }

    /** Creative rasmi — reklama bo'yicha bir marta; ruxsat yo'q / xato — kesh muddati davomida qayta so'ralmaydi. */
    private void ensureThumbnail(MetaAd ad, Run run) {
        if (ad.getThumbnailUrl() != null
                || (ad.getThumbnailStatus() != null && recent(ad.getThumbnailCheckedAt()))) {
            return;
        }
        try {
            JsonNode node = call(() -> graph.getAdCreative(ad.getAdId()), run);
            String url = text(node.path("creative"), "thumbnail_url");
            ad.setThumbnailUrl(url);
            ad.setThumbnailStatus(url != null ? MetaAd.OK : MetaAd.NOT_FOUND);
        } catch (MetaApiException e) {
            ad.setThumbnailStatus(e.isPermission() ? MetaAd.NO_PERMISSION
                : e.isNotFound() ? MetaAd.NOT_FOUND : MetaAd.ERROR);
        } catch (RateLimitedException e) {
            return;   // rasm ixtiyoriy — keyingi safar
        }
        ad.setThumbnailCheckedAt(LocalDateTime.now());
        save(ad, run);
    }

    /** Chegara xatosida kutib qayta; boshqa xato — o'zi. */
    private JsonNode call(java.util.function.Supplier<JsonNode> request, Run run) {
        int retries = Math.max(properties.getAttributionMaxRetries(), 0);
        for (int attempt = 0; ; attempt++) {
            run.graphCalls++;
            try {
                return request.get();
            } catch (MetaApiException e) {
                if (!e.isRateLimit()) {
                    throw e;
                }
                if (attempt >= retries) {
                    throw new RateLimitedException(e.getMessage());
                }
                long wait = Math.max(properties.getAttributionBackoffMs(), 0) * (1L << attempt);
                log.warn("Meta: so'rovlar chegarasi ({}), {} ms kutib qayta ({}/{})", e.getCode(), wait, attempt + 1,
                    retries);
                pause(wait);
            }
        }
    }

    // ── Yozish ───────────────────────────────────────────────────────────

    private void apply(Long leadId, Attribution a) {
        tx.executeWithoutResult(s -> leadRepository.findById(leadId).ifPresent(lead -> {
            Ids ids = a.ids();
            if (ids.adId() != null) {
                lead.setMetaAdId(ids.adId());
            }
            if (ids.adsetId() != null) {
                lead.setMetaAdsetId(ids.adsetId());
            }
            if (ids.campaignId() != null) {
                lead.setMetaCampaignId(ids.campaignId());
            }
            if (ids.platform() != null) {
                lead.setMetaPlatform(ids.platform());
            }
            if (ids.organic() != null) {
                lead.setMetaIsOrganic(ids.organic());
            }
            // Nomlar faqat ma'lum bo'lsa — IDS_ONLY oldingi nomlarni o'chirmaydi
            if (a.adName() != null) {
                lead.setMetaAdName(a.adName());
            }
            if (a.adsetName() != null) {
                lead.setMetaAdsetName(a.adsetName());
            }
            if (a.campaignName() != null) {
                lead.setMetaCampaignName(a.campaignName());
            }
            lead.setMetaAttributionStatus(a.status());
            lead.setMetaAttributedAt(LocalDateTime.now());
            leadRepository.save(lead);
        }));
    }

    private void markError(Long leadId) {
        tx.executeWithoutResult(s -> leadRepository.findById(leadId).ifPresent(lead -> {
            lead.setMetaAttributionStatus(ERROR);
            lead.setMetaAttributedAt(LocalDateTime.now());
            leadRepository.save(lead);
        }));
    }

    private MetaAd cached(String adId, Run run) {
        MetaAd memo = run.memo.get(adId);
        if (memo != null) {
            return memo;
        }
        MetaAd found = tx.execute(s -> adRepository.findById(adId).orElse(null));
        if (found != null) {
            run.memo.put(adId, found);
        }
        return found;
    }

    private void save(MetaAd ad, Run run) {
        run.memo.put(ad.getAdId(), ad);
        if (!run.dryRun) {
            MetaAd saved = tx.execute(s -> adRepository.save(ad));
            run.memo.put(ad.getAdId(), saved);
        }
    }

    private static Attribution fromAd(Ids known, MetaAd ad, String status, String message) {
        Ids ids = known.or(new Ids(ad.getAdId(), ad.getAdsetId(), ad.getCampaignId(), null, null));
        return new Attribution(ids, ad.getAdName(), ad.getAdsetName(), ad.getCampaignName(), status, message);
    }

    private boolean recent(LocalDateTime at) {
        return at != null && at.isAfter(LocalDateTime.now()
            .minusHours(Math.max(properties.getAttributionNegativeCacheHours(), 0)));
    }

    /** Lidning xom Graph JSON idan ID lar (webhook lidida ad_id / adset_id / campaign_id / platform bor). */
    private Ids rawIds(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Ids.EMPTY;
        }
        try {
            return Ids.of(objectMapper.readTree(rawJson));
        } catch (Exception e) {
            return Ids.EMPTY;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node != null ? node.get(field) : null;
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asText(null);
        return s != null && !s.isBlank() ? s : null;
    }

    private static void pause(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
