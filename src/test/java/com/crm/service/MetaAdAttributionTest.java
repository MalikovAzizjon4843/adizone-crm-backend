package com.crm.service;

import com.crm.billing.support.AbstractBillingIT;
import com.crm.entity.Lead;
import com.crm.entity.MetaAd;
import com.crm.entity.MetaWebhookEvent;
import com.crm.entity.Payment;
import com.crm.entity.Student;
import com.crm.entity.User;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.StudentStatus;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRepository;
import com.crm.repository.MetaAdRepository;
import com.crm.repository.MetaWebhookEventRepository;
import com.crm.repository.PaymentRepository;
import com.crm.repository.StudentRepository;
import com.crm.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Meta reklama atributsiyasi (V98): yangi lidda atributlar (Graph mock), {@code meta_ads} keshi, ruxsat yo'q holati,
 * backfill dryRun/apply va chegara, filtr ({@code ads}, {@code campaigns}), {@code /api/leads/ad-options},
 * {@code /api/analytics/leads-by-ad}.
 */
@TestPropertySource(properties = {
    "meta.attribution-backoff-ms=0",
    "meta.attribution-request-delay-ms=0",
    "meta.attribution-max-retries=2"
})
class MetaAdAttributionTest extends AbstractBillingIT {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @MockBean MetaGraphClient graph;

    @Autowired MetaLeadProcessingService processing;
    @Autowired MetaAdAttributionService attribution;
    @Autowired MetaWebhookEventRepository eventRepository;
    @Autowired LeadRepository leadRepository;
    @Autowired MetaAdRepository adRepository;
    @Autowired StudentRepository studentRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired UserRepository userRepository;
    @Autowired ObjectMapper om;

    private User sa;

    @BeforeEach
    void setUp() {
        sa = newUser(UserRole.SUPER_ADMIN);
    }

    // ── Yangi lid ─────────────────────────────────────────────────────

    @Test
    void newLead_namesAndThumbnail_thenCacheForSameAd() throws Exception {
        leadNode("lg-1", "ad-1", "ig", false);
        leadNode("lg-2", "ad-1", "fb", false);
        when(graph.getLeadAttribution(anyString(), eq(true))).thenReturn(json("""
            {"ad_id":"ad-1","ad_name":"Video: IELTS 7+","adset_id":"as-1","adset_name":"Toshkent 18-25",
             "campaign_id":"c-1","campaign_name":"Kuzgi qabul","form_id":"f-1","platform":"ig","is_organic":false}"""));
        when(graph.getAdCreative("ad-1")).thenReturn(json("""
            {"id":"ad-1","creative":{"thumbnail_url":"https://cdn.example.test/t1.jpg"}}"""));

        Lead l1 = process("lg-1");
        assertThat(l1.getMetaAdId()).isEqualTo("ad-1");
        assertThat(l1.getMetaAdName()).isEqualTo("Video: IELTS 7+");
        assertThat(l1.getMetaAdsetId()).isEqualTo("as-1");
        assertThat(l1.getMetaAdsetName()).isEqualTo("Toshkent 18-25");
        assertThat(l1.getMetaCampaignId()).isEqualTo("c-1");
        assertThat(l1.getMetaCampaignName()).isEqualTo("Kuzgi qabul");
        assertThat(l1.getMetaPlatform()).isEqualTo("ig");
        assertThat(l1.getMetaIsOrganic()).isFalse();
        assertThat(l1.getMetaAttributionStatus()).isEqualTo(MetaAdAttributionService.FULL);
        MetaAd ad = adRepository.findById("ad-1").orElseThrow();
        assertThat(ad.getAdName()).isEqualTo("Video: IELTS 7+");
        assertThat(ad.getThumbnailUrl()).isEqualTo("https://cdn.example.test/t1.jpg");
        assertThat(ad.getNamesStatus()).isEqualTo(MetaAd.OK);

        // Ikkinchi lid shu reklamadan — nomlar keshdan, Graph qayta so'ralmaydi
        Lead l2 = process("lg-2");
        assertThat(l2.getMetaAdName()).isEqualTo("Video: IELTS 7+");
        assertThat(l2.getMetaCampaignName()).isEqualTo("Kuzgi qabul");
        assertThat(l2.getMetaPlatform()).isEqualTo("fb");   // platforma lidning o'zidan
        assertThat(l2.getMetaAttributionStatus()).isEqualTo(MetaAdAttributionService.FULL);
        verify(graph, times(1)).getLeadAttribution(anyString(), anyBoolean());
        verify(graph, times(1)).getAdCreative("ad-1");

        // API javobida
        JsonNode resp = data(mvc.perform(get("/api/leads/" + l1.getId()).with(as(sa))).andExpect(status().isOk()));
        assertThat(resp.get("metaAdId").asText()).isEqualTo("ad-1");
        assertThat(resp.get("metaAdName").asText()).isEqualTo("Video: IELTS 7+");
        assertThat(resp.get("metaCampaignName").asText()).isEqualTo("Kuzgi qabul");
        assertThat(resp.get("metaPlatform").asText()).isEqualTo("ig");
        assertThat(resp.get("metaIsOrganic").asBoolean()).isFalse();
        assertThat(resp.get("metaAttributionStatus").asText()).isEqualTo("FULL");
    }

    @Test
    void newLead_noAdsRead_idsOnly_negativeCache_andErrorsNeverLoseLead() throws Exception {
        leadNode("lg-10", "ad-9", "fb", false);
        leadNode("lg-11", "ad-9", "fb", false);
        when(graph.getLeadAttribution(anyString(), eq(true)))
            .thenThrow(new MetaApiException("Meta xatosi 200: ads_read", 200, 0));

        Lead l1 = process("lg-10");
        assertThat(l1.getMetaAdId()).isEqualTo("ad-9");
        assertThat(l1.getMetaAdsetId()).isEqualTo("as-9");
        assertThat(l1.getMetaCampaignId()).isEqualTo("c-9");
        assertThat(l1.getMetaAdName()).isNull();
        assertThat(l1.getMetaCampaignName()).isNull();
        assertThat(l1.getMetaAttributionStatus()).isEqualTo(MetaAdAttributionService.IDS_ONLY);
        MetaAd ad = adRepository.findById("ad-9").orElseThrow();
        assertThat(ad.getNamesStatus()).isEqualTo(MetaAd.NO_PERMISSION);
        assertThat(ad.getAdName()).isNull();
        assertThat(ad.getCampaignId()).isEqualTo("c-9");

        // Ikkinchi lid — "ruxsat yo'q" keshda: Graph qayta so'ralmaydi, ID lar baribir yoziladi
        Lead l2 = process("lg-11");
        assertThat(l2.getMetaAdId()).isEqualTo("ad-9");
        assertThat(l2.getMetaAttributionStatus()).isEqualTo(MetaAdAttributionService.IDS_ONLY);
        verify(graph, times(1)).getLeadAttribution(anyString(), eq(true));
        verify(graph, never()).getLeadAttribution(anyString(), eq(false));   // ID lar lidning o'zida bor edi
        verify(graph, never()).getAdCreative(anyString());

        // Graph butunlay yiqilsa ham lid yaratiladi va event PROCESSED
        leadNode("lg-12", "ad-77", "fb", false);
        doThrow(new RuntimeException("tarmoq uzildi")).when(graph).getLeadAttribution(eq("lg-12"), anyBoolean());
        Lead l3 = process("lg-12");
        assertThat(l3.getMetaAdId()).isEqualTo("ad-77");   // ingest'da darhol
        assertThat(eventRepository.findAll().stream().filter(e -> "lg-12".equals(e.getLeadgenId()))
            .findFirst().orElseThrow().getStatus()).isEqualTo(MetaWebhookEvent.STATUS_PROCESSED);

        // Organik lid — reklamasiz, ID uchun qayta so'rov yo'q
        leadNode("lg-13", null, "fb", true);
        Lead l4 = process("lg-13");
        assertThat(l4.getMetaAdId()).isNull();
        assertThat(l4.getMetaIsOrganic()).isTrue();
        assertThat(l4.getMetaAttributionStatus()).isEqualTo(MetaAdAttributionService.IDS_ONLY);
    }

    // ── Backfill ──────────────────────────────────────────────────────

    @Test
    void backfill_dryRunWritesNothing_applyWrites_onlyMissing_andRoles() throws Exception {
        Long full = metaLead("lg-b1", "{\"ad_id\":\"ad-b1\",\"platform\":\"ig\"}", "2026-09-05T10:00");
        Long gone = metaLead("lg-b2", "{\"ad_id\":\"ad-b2\"}", "2026-09-05T11:00");
        Long noPerm = metaLead("lg-b3", "{\"ad_id\":\"ad-b3\",\"adset_id\":\"as-b3\",\"campaign_id\":\"c-b3\"}",
            "2026-09-05T12:00");
        manualLead();   // leadgen_id yo'q — nomzod emas
        when(graph.getLeadAttribution(eq("lg-b1"), eq(true))).thenReturn(json("""
            {"ad_id":"ad-b1","ad_name":"Reels 1","adset_id":"as-b1","adset_name":"S1","campaign_id":"c-b1",
             "campaign_name":"Kampaniya B","platform":"ig","is_organic":false}"""));
        when(graph.getAdCreative("ad-b1")).thenThrow(new MetaApiException("Meta xatosi 10", 10, 0));
        when(graph.getLeadAttribution(eq("lg-b2"), anyBoolean()))
            .thenThrow(new MetaApiException("Meta xatosi 100/33", 100, 0, 33));
        when(graph.getLeadAttribution(eq("lg-b3"), eq(true)))
            .thenThrow(new MetaApiException("Meta xatosi 200", 200, 0));

        // Faqat SUPER_ADMIN
        mvc.perform(post("/api/admin/meta/backfill-ad-attribution").with(as(newUser(UserRole.ADMIN))))
            .andExpect(status().isForbidden());

        // dryRun (standart) — hisobot bor, bazada hech narsa o'zgarmaydi
        JsonNode dry = data(mvc.perform(post("/api/admin/meta/backfill-ad-attribution").with(as(sa)))
            .andExpect(status().isOk()));
        assertThat(dry.get("dryRun").asBoolean()).isTrue();
        assertThat(dry.get("candidates").asInt()).isEqualTo(3);
        assertThat(dry.get("updated").asInt()).isEqualTo(1);
        assertThat(dry.get("noPermission").asInt()).isEqualTo(1);
        assertThat(dry.get("notFound").asInt()).isEqualTo(1);
        assertThat(dry.get("errors").asInt()).isZero();
        assertThat(dry.get("stoppedByRateLimit").asBoolean()).isFalse();
        assertThat(dry.get("remaining").asInt()).isZero();
        assertThat(dry.get("rows").get(0).get("adName").asText()).isEqualTo("Reels 1");
        assertThat(leadRepository.findById(full).orElseThrow().getMetaAdName()).isNull();
        assertThat(leadRepository.findById(full).orElseThrow().getMetaAttributionStatus()).isNull();
        assertThat(adRepository.count()).isZero();

        // apply
        JsonNode applied = data(mvc.perform(post("/api/admin/meta/backfill-ad-attribution")
            .param("dryRun", "false").with(as(sa))).andExpect(status().isOk()));
        assertThat(applied.get("updated").asInt()).isEqualTo(1);
        assertThat(applied.get("remaining").asInt()).isZero();
        Lead f = leadRepository.findById(full).orElseThrow();
        assertThat(f.getMetaAdName()).isEqualTo("Reels 1");
        assertThat(f.getMetaCampaignName()).isEqualTo("Kampaniya B");
        assertThat(f.getMetaAttributionStatus()).isEqualTo("FULL");
        Lead g = leadRepository.findById(gone).orElseThrow();
        assertThat(g.getMetaAttributionStatus()).isEqualTo("NOT_FOUND");
        assertThat(g.getMetaAdId()).isEqualTo("ad-b2");   // xom JSON dan
        Lead n = leadRepository.findById(noPerm).orElseThrow();
        assertThat(n.getMetaAttributionStatus()).isEqualTo("IDS_ONLY");
        assertThat(n.getMetaCampaignId()).isEqualTo("c-b3");
        assertThat(n.getMetaAdName()).isNull();
        MetaAd b1 = adRepository.findById("ad-b1").orElseThrow();
        assertThat(b1.getThumbnailStatus()).isEqualTo(MetaAd.NO_PERMISSION);
        assertThat(b1.getThumbnailUrl()).isNull();

        // onlyMissing — FULL va NOT_FOUND qayta so'ralmaydi; IDS_ONLY — negativ keshdan, Graph'siz
        JsonNode again = data(mvc.perform(post("/api/admin/meta/backfill-ad-attribution")
            .param("dryRun", "false").with(as(sa))).andExpect(status().isOk()));
        assertThat(again.get("candidates").asInt()).isEqualTo(1);
        assertThat(again.get("noPermission").asInt()).isEqualTo(1);
        assertThat(again.get("graphCalls").asInt()).isZero();
        assertThat(again.get("cacheHits").asInt()).isEqualTo(1);
    }

    /**
     * Prod: 1151 nomzod, limit 500 → "remaining" 0 qaytardi (partiya ichidagi qoldiq edi). Endi — onlyMissing
     * shartiga mos va hali urinilmagan lidlar; keyingi chaqiruv yangilarini oladi (IDS_ONLY qolganlari oxirida).
     */
    @Test
    void backfill_remaining_countsNotAttempted_andNextBatchTakesNewLeads() throws Exception {
        List<Long> leads = new java.util.ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            leads.add(metaLead("lg-p" + i, "{\"ad_id\":\"ad-p" + i + "\"}", "2026-09-05T1" + i + ":00"));
        }
        // Hammasi IDS_ONLY (ads_read yo'q) — onlyMissing nomzodligicha qoladi
        when(graph.getLeadAttribution(org.mockito.ArgumentMatchers.startsWith("lg-p"), eq(true)))
            .thenThrow(new MetaApiException("Meta xatosi 200", 200, 0));

        var dry = attribution.backfill(true, true, 2);
        assertThat(dry.candidates()).isEqualTo(2);
        assertThat(dry.processed()).isEqualTo(2);
        assertThat(dry.remaining()).isEqualTo(3);                 // shu partiyadan keyin
        assertThat(leadRepository.findById(leads.get(0)).orElseThrow().getMetaAttributedAt()).isNull();

        var first = attribution.backfill(false, true, 2);
        assertThat(rowIds(first)).containsExactly(leads.get(0), leads.get(1));
        assertThat(first.noPermission()).isEqualTo(2);
        assertThat(first.remaining()).isEqualTo(3);

        var second = attribution.backfill(false, true, 2);
        assertThat(rowIds(second)).containsExactly(leads.get(2), leads.get(3));   // avvalgi 2 tasi emas
        assertThat(second.remaining()).isEqualTo(1);

        var third = attribution.backfill(false, true, 2);
        assertThat(rowIds(third)).containsExactly(leads.get(4), leads.get(0));    // urinilmagan, keyin eng eski
        assertThat(third.remaining()).isZero();

        // Standart partiya — 200 (nginx 60 s)
        assertThat(new com.crm.config.MetaProperties().getAttributionBackfillLimit()).isEqualTo(200);
    }

    private static List<Long> rowIds(com.crm.dto.response.MetaAdDtos.BackfillReport r) {
        return r.rows().stream().map(com.crm.dto.response.MetaAdDtos.BackfillRow::leadId).toList();
    }

    @Test
    void backfill_rateLimit_retriesThenStops_reportsRemaining() throws Exception {
        metaLead("lg-r1", "{\"ad_id\":\"ad-r1\"}", "2026-09-05T10:00");
        metaLead("lg-r2", "{\"ad_id\":\"ad-r2\"}", "2026-09-05T11:00");
        metaLead("lg-r3", "{\"ad_id\":\"ad-r3\"}", "2026-09-05T12:00");
        MetaApiException limit = new MetaApiException("Meta xatosi 17", 17, 0);
        // r1: bir marta chegara, keyin muvaffaqiyat; r2: hamisha chegara → to'xtaydi; r3 — qoladi
        when(graph.getLeadAttribution(eq("lg-r1"), eq(true))).thenThrow(limit).thenReturn(json("""
            {"ad_id":"ad-r1","ad_name":"R1","campaign_id":"c-r","campaign_name":"CR"}"""));
        when(graph.getAdCreative("ad-r1")).thenReturn(json("{\"id\":\"ad-r1\"}"));
        when(graph.getLeadAttribution(eq("lg-r2"), eq(true))).thenThrow(limit);

        MetaAdDtosAssert report = new MetaAdDtosAssert(attribution.backfill(false, true, null));
        assertThat(report.r.updated()).isEqualTo(1);
        assertThat(report.r.stoppedByRateLimit()).isTrue();
        assertThat(report.r.processed()).isEqualTo(1);
        assertThat(report.r.remaining()).isEqualTo(2);
        verify(graph, times(3)).getLeadAttribution(eq("lg-r2"), eq(true));   // 1 + 2 qayta urinish
        verify(graph, never()).getLeadAttribution(eq("lg-r3"), anyBoolean());
        assertThat(leadRepository.findByMetaLeadgenId("lg-r1").orElseThrow().getMetaAdName()).isEqualTo("R1");
        assertThat(leadRepository.findByMetaLeadgenId("lg-r2").orElseThrow().getMetaAttributionStatus()).isNull();
    }

    @Test
    void permissions_reportsGrantedAndMissing() throws Exception {
        when(graph.getPermissions()).thenReturn(json("""
            {"data":[{"permission":"leads_retrieval","status":"granted"},
                     {"permission":"pages_show_list","status":"granted"},
                     {"permission":"ads_read","status":"declined"},
                     {"permission":"email","status":"granted"}]}"""));
        JsonNode p = data(mvc.perform(get("/api/admin/meta/permissions").with(as(sa))).andExpect(status().isOk()));
        assertThat(p.get("checked").asBoolean()).isTrue();
        assertThat(p.get("canReadLeads").asBoolean()).isTrue();
        assertThat(p.get("canReadAdNames").asBoolean()).isFalse();
        assertThat(statusOf(p, "ads_read")).isEqualTo("declined");
        assertThat(statusOf(p, "pages_read_engagement")).isEqualTo("missing");
        assertThat(statusOf(p, "email")).isEqualTo("granted");

        doThrow(new MetaApiException("System User tokeni sozlanmagan", 0, 0)).when(graph).getPermissions();
        JsonNode fail = data(mvc.perform(get("/api/admin/meta/permissions").with(as(sa))).andExpect(status().isOk()));
        assertThat(fail.get("checked").asBoolean()).isFalse();
        assertThat(statusOf(fail, "leads_retrieval")).isEqualTo("missing");
    }

    // ── Filtr, variantlar, analitika ──────────────────────────────────

    @Test
    void filter_adOptions_scope_andLeadsByAd() throws Exception {
        User manager = newUser(UserRole.SALES_MANAGER);
        Long a1 = attributed("lg-f1", "ad-A", "Video A", "c-X", "Kampaniya X", "2026-09-02T10:00", manager);
        attributed("lg-f2", "ad-A", "Video A", "c-X", "Kampaniya X", "2026-09-03T10:00", sa);
        attributed("lg-f3", "ad-B", null, "c-X", null, "2026-09-04T10:00", sa);   // nomsiz (IDS_ONLY)
        attributed("lg-f4", "ad-C", "Video C", "c-Y", "Kampaniya Y", "2026-08-20T10:00", sa);   // davrdan tashqari
        Long organic = metaLead("lg-f5", "{}", "2026-09-05T10:00");
        Long manual = manualLead();
        inTx(() -> adRepository.save(MetaAd.builder().adId("ad-B").adName("Video B (kesh)").campaignId("c-X")
            .campaignName("Kampaniya X").thumbnailUrl("https://cdn.example.test/b.jpg").namesStatus(MetaAd.OK)
            .build()));

        // Filtr: ads, campaigns, none
        assertThat(ids(get("/api/leads").param("ads", "ad-A"))).hasSize(2).contains(a1);
        assertThat(ids(get("/api/leads").param("ads", "ad-A,ad-B"))).hasSize(3);
        assertThat(ids(get("/api/leads").param("ads", "ad-B").param("ads", "ad-C"))).hasSize(2);
        assertThat(ids(get("/api/leads").param("campaigns", "c-X"))).hasSize(3);
        assertThat(ids(get("/api/leads").param("campaigns", "c-Y,none"))).containsExactlyInAnyOrder(
            leadRepository.findByMetaLeadgenId("lg-f4").orElseThrow().getId(), organic, manual);
        assertThat(ids(get("/api/leads").param("ads", "none"))).containsExactlyInAnyOrder(organic, manual);
        assertThat(ids(get("/api/leads").param("ads", "ad-A").param("campaigns", "c-Y"))).isEmpty();

        // ad-options: lid soni bo'yicha; nom keshdan to'ldiriladi
        JsonNode opts = data(mvc.perform(get("/api/leads/ad-options").with(as(sa))).andExpect(status().isOk()));
        JsonNode ads = opts.get("ads");
        assertThat(ads).hasSize(3);
        assertThat(ads.get(0).get("adId").asText()).isEqualTo("ad-A");
        assertThat(ads.get(0).get("leads").asLong()).isEqualTo(2);
        assertThat(ads.get(0).get("adName").asText()).isEqualTo("Video A");
        JsonNode b = find(ads, "adId", "ad-B");
        assertThat(b.get("adName").asText()).isEqualTo("Video B (kesh)");
        assertThat(b.get("thumbnailUrl").asText()).isEqualTo("https://cdn.example.test/b.jpg");
        JsonNode campaigns = opts.get("campaigns");
        assertThat(campaigns.get(0).get("campaignId").asText()).isEqualTo("c-X");
        assertThat(campaigns.get(0).get("leads").asLong()).isEqualTo(3);
        assertThat(campaigns.get(0).get("campaignName").asText()).isEqualTo("Kampaniya X");
        assertThat(opts.get("withoutAd").asLong()).isEqualTo(1);

        // SALES_MANAGER — faqat o'z lidlari
        JsonNode mine = data(mvc.perform(get("/api/leads/ad-options").with(as(manager))).andExpect(status().isOk()));
        assertThat(mine.get("ads")).hasSize(1);
        assertThat(mine.get("ads").get(0).get("leads").asLong()).isEqualTo(1);

        // leads-by-ad: a1 o'quvchiga aylangan va to'lagan
        Long student = studentFromLead(a1);
        payment(student, 400_000, "2026-09-10");
        JsonNode report = data(mvc.perform(get("/api/analytics/leads-by-ad")
                .param("from", "2026-09-01").param("to", "2026-09-30").with(as(sa)))
            .andExpect(status().isOk()));
        assertThat(report.get("total").get("leads").asLong()).isEqualTo(4);   // a1, f2, f3, organik; f4 tashqarida, qo'lda — Meta emas
        JsonNode rows = report.get("rows");
        assertThat(rows.get(0).get("key").asText()).isEqualTo("ad-A");
        assertThat(rows.get(0).get("leads").asLong()).isEqualTo(2);
        assertThat(rows.get(0).get("converted").asLong()).isEqualTo(1);
        assertThat(rows.get(0).get("paid").asLong()).isEqualTo(1);
        assertThat(rows.get(0).get("revenue").decimalValue()).isEqualByComparingTo("400000");
        assertThat(rows.get(0).get("conversionPercent").decimalValue()).isEqualByComparingTo("50.0");
        assertThat(rows.get(0).get("paidPercent").decimalValue()).isEqualByComparingTo("50.0");
        assertThat(rows.get(0).get("campaignName").asText()).isEqualTo("Kampaniya X");
        JsonNode rb = find(rows, "key", "ad-B");
        assertThat(rb.get("adName").asText()).isEqualTo("Video B (kesh)");
        assertThat(rb.get("converted").asLong()).isZero();
        assertThat(rows.get(rows.size() - 1).get("key").asText()).isEqualTo("NONE");
        assertThat(rows.get(rows.size() - 1).get("leads").asLong()).isEqualTo(1);

        mvc.perform(get("/api/analytics/leads-by-ad").param("from", "2026-09-30").param("to", "2026-09-01")
            .with(as(sa))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analytics/leads-by-ad").with(as(manager))).andExpect(status().isForbidden());
    }

    // ── Yordamchilar ──────────────────────────────────────────────────

    /** Bir qatorli o'ram (record maydonlari uchun). */
    private record MetaAdDtosAssert(com.crm.dto.response.MetaAdDtos.BackfillReport r) {
    }

    /** Graph getLead javobi (forma noma'lum — ingest baribir lid yaratadi). */
    private void leadNode(String leadgenId, String adId, String platform, boolean organic) throws Exception {
        String ad = adId == null ? "" : "\"ad_id\":\"" + adId + "\",\"adset_id\":\"as-" + adId.substring(3)
            + "\",\"campaign_id\":\"c-" + adId.substring(3) + "\",";
        int n = SEQ.incrementAndGet();
        when(graph.getLead(leadgenId)).thenReturn(json("{\"id\":\"" + leadgenId + "\"," + ad
            + "\"form_id\":\"f-1\",\"platform\":\"" + platform + "\",\"is_organic\":" + organic
            + ",\"created_time\":\"2026-09-15T05:00:00+0000\",\"field_data\":["
            + "{\"name\":\"full_name\",\"values\":[\"Meta Lid " + n + "\"]},"
            + "{\"name\":\"phone_number\",\"values\":[\"+99890" + String.format("%07d", n) + "\"]}]}"));
    }

    private Lead process(String leadgenId) {
        Long eventId = inTx(() -> eventRepository.save(MetaWebhookEvent.builder().leadgenId(leadgenId).formId("f-1")
            .pageId("p-1").status(MetaWebhookEvent.STATUS_PENDING).attempts(0).receivedAt(Instant.now()).build())
            .getId());
        processing.processOne(eventId);
        return leadRepository.findByMetaLeadgenId(leadgenId).orElseThrow();
    }

    private Long metaLead(String leadgenId, String rawJson, String createdAt) {
        return inTx(() -> {
            Lead l = leadRepository.save(Lead.builder().fullName("Lid " + SEQ.incrementAndGet())
                .phone("+99893" + String.format("%07d", SEQ.incrementAndGet())).status("NEW").converted(false)
                .assignedUser(userRepository.findById(sa.getId()).orElseThrow())
                .metaLeadgenId(leadgenId).metaFormId("f-1").metaRawJson(rawJson).build());
            l.setCreatedAt(LocalDateTime.parse(createdAt));
            return leadRepository.save(l).getId();
        });
    }

    private Long manualLead() {
        return inTx(() -> leadRepository.save(Lead.builder().fullName("Qo'lda " + SEQ.incrementAndGet())
            .phone("+99894" + String.format("%07d", SEQ.incrementAndGet())).status("NEW").converted(false)
            .assignedUser(userRepository.findById(sa.getId()).orElseThrow()).build()).getId());
    }

    private Long attributed(String leadgenId, String adId, String adName, String campaignId, String campaignName,
                            String createdAt, User owner) {
        Long id = metaLead(leadgenId, "{}", createdAt);
        inTx(() -> {
            Lead l = leadRepository.findById(id).orElseThrow();
            l.setMetaAdId(adId);
            l.setMetaAdName(adName);
            l.setMetaCampaignId(campaignId);
            l.setMetaCampaignName(campaignName);
            l.setMetaAttributionStatus(adName != null ? "FULL" : "IDS_ONLY");
            l.setAssignedUser(userRepository.findById(owner.getId()).orElseThrow());
            return leadRepository.save(l);
        });
        return id;
    }

    private Long studentFromLead(Long leadId) {
        return inTx(() -> {
            Student s = studentRepository.save(Student.builder().firstName("Konv").lastName("O'quvchi")
                .phone("+99895" + String.format("%07d", SEQ.incrementAndGet())).status(StudentStatus.ACTIVE)
                .convertedFromLeadId(leadId).build());
            Lead l = leadRepository.findById(leadId).orElseThrow();
            l.setStudent(s);
            l.setConverted(true);
            l.setConvertedAt(LocalDateTime.parse("2026-09-06T12:00"));
            leadRepository.save(l);
            return s.getId();
        });
    }

    private void payment(Long studentId, long cash, String date) {
        inTx(() -> paymentRepository.save(Payment.builder()
            .student(studentRepository.findById(studentId).orElseThrow())
            .amount(BigDecimal.valueOf(cash)).cashAmount(BigDecimal.valueOf(cash))
            .paymentDate(LocalDate.parse(date)).status(PaymentStatus.PAID)
            .receiptNumber("MAD-" + SEQ.incrementAndGet()).build()));
    }

    private User newUser(UserRole role) {
        String username = "mad-" + role.name().toLowerCase() + "-" + SEQ.incrementAndGet() + "-" + System.nanoTime() % 100_000;
        return inTx(() -> userRepository.save(User.builder().username(username).password("x").firstName("Test")
            .lastName(role.name()).role(role).isActive(true).build()));
    }

    private static RequestPostProcessor as(User u) {
        return user(u.getUsername()).roles(u.getRole().name());
    }

    private List<Long> ids(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req)
            throws Exception {
        JsonNode content = data(mvc.perform(req.param("size", "100").with(as(sa))).andExpect(status().isOk()))
            .get("content");
        return java.util.stream.StreamSupport.stream(content.spliterator(), false)
            .map(n -> n.get("id").asLong()).toList();
    }

    private static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        throw new AssertionError(field + "=" + value + " topilmadi: " + array);
    }

    private static String statusOf(JsonNode permissions, String name) {
        return find(permissions.get("permissions"), "permission", name).get("status").asText();
    }

    private JsonNode json(String s) throws Exception {
        return om.readTree(s);
    }

    private JsonNode data(ResultActions result) throws Exception {
        return om.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }
}
