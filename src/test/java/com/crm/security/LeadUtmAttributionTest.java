package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRepository;
import com.crm.util.UtmUrls;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V101 TASK 2 — sayt UTM atributsiyasi: {@code POST /api/leads/public} UTM bilan / siz (snake_case, landing URL dan
 * ajratish, klik ID, validatsiya), {@code LeadFilter} UTM filtrlari, {@code GET /api/leads/utm-options},
 * UTM havolalar CRUD + tayyor URL + lidlar soni, {@code GET /api/analytics/leads-by-utm}.
 */
class LeadUtmAttributionTest extends Phase5ItBase {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired LeadRepository leadRepository;
    @Autowired ObjectMapper objectMapper;

    private User admin;
    private User head;
    private User sm;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        head = newUser(UserRole.SALES_HEAD);
        sm = newUser(UserRole.SALES_MANAGER);
    }

    private JsonNode json(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String phone() {
        return "+99891" + String.format("%07d", 3_000_000 + SEQ.incrementAndGet());
    }

    private ResultActions publicLead(String extraJson) throws Exception {
        return mvc.perform(post("/api/leads/public").contentType(MediaType.APPLICATION_JSON)
            .content("{\"fullName\":\"Sayt lidi\",\"phone\":\"" + phone() + "\"" + extraJson + "}"));
    }

    private Lead reload(long id) {
        return inTx(() -> leadRepository.findById(id).orElseThrow());
    }

    private List<Long> ids(User as, String... params) throws Exception {
        var req = get("/api/leads").with(as(as)).param("size", "100");
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        List<Long> out = new ArrayList<>();
        json(mvc.perform(req).andExpect(status().isOk())).at("/data/content").forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    // ── public lid ──────────────────────────────────────────────────────

    @Test
    void publicLead_withUtm_explicitAndSnakeCase_storedAndReturned() throws Exception {
        JsonNode created = json(publicLead(",\"utmSource\":\" facebook \",\"utm_medium\":\"cpc\","
                + "\"utm_campaign\":\"kuz-2026\",\"utmContent\":\"video-1\",\"utm_term\":\"ingliz tili\","
                + "\"fbclid\":\"FB.123\",\"landing_url\":\"https://adizone.uz/kurs?x=1\","
                + "\"referrer\":\"https://www.instagram.com/\",\"firstSeenAt\":\"2026-12-01T10:15:00+05:00\"")
            .andExpect(status().isCreated()));
        long id = created.at("/data/id").asLong();
        assertThat(created.at("/data/utmSource").asText()).isEqualTo("facebook");
        assertThat(created.at("/data/utmCampaign").asText()).isEqualTo("kuz-2026");
        assertThat(created.at("/data/pipelineCode").asText()).isEqualTo("SALES");

        Lead l = reload(id);
        assertThat(l.getSource()).isEqualTo("WEBSITE");
        assertThat(l.getUtmSource()).isEqualTo("facebook");
        assertThat(l.getUtmMedium()).isEqualTo("cpc");
        assertThat(l.getUtmCampaign()).isEqualTo("kuz-2026");
        assertThat(l.getUtmContent()).isEqualTo("video-1");
        assertThat(l.getUtmTerm()).isEqualTo("ingliz tili");
        assertThat(l.getClickId()).isEqualTo("FB.123");
        assertThat(l.getLandingUrl()).isEqualTo("https://adizone.uz/kurs?x=1");
        assertThat(l.getReferrer()).isEqualTo("https://www.instagram.com/");
        assertThat(l.getFirstSeenAt()).isNotNull();
    }

    @Test
    void publicLead_utmFromLandingUrl_withoutUtm_andValidation() throws Exception {
        long fromLanding = json(publicLead(",\"landingUrl\":\"https://adizone.uz/?utm_source=google&utm_medium=cpc"
                + "&utm_campaign=Qish%20aksiya&utm_content=banner%2B2&gclid=G-77\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        Lead l = reload(fromLanding);
        assertThat(l.getUtmSource()).isEqualTo("google");
        assertThat(l.getUtmCampaign()).isEqualTo("Qish aksiya");
        assertThat(l.getUtmContent()).isEqualTo("banner+2");
        assertThat(l.getClickId()).isEqualTo("G-77");

        long plain = json(publicLead("").andExpect(status().isCreated())).at("/data/id").asLong();
        Lead p = reload(plain);
        assertThat(p.getUtmSource()).isNull();
        assertThat(p.getLandingUrl()).isNull();
        assertThat(p.getClickId()).isNull();

        // Yaroqsiz referrer lidni yo'qotmaydi — tashlanadi
        long badRef = json(publicLead(",\"referrer\":\"android-app://com.google.android.gm/\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        assertThat(reload(badRef).getReferrer()).isNull();

        publicLead(",\"landingUrl\":\"javascript:alert(1)\"")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.utm.urlInvalid"));
        publicLead(",\"utmSource\":\"" + "x".repeat(256) + "\"")
            .andExpect(status().isBadRequest());
        publicLead(",\"firstSeenAt\":\"kecha\"")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.utm.firstSeenAtInvalid"));
    }

    // ── filtr va utm-options ────────────────────────────────────────────

    @Test
    void filterByUtm_andUtmOptionsWithCounts() throws Exception {
        long a = json(publicLead(",\"utmSource\":\"facebook\",\"utmCampaign\":\"kuz\",\"utmContent\":\"video-1\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        long b = json(publicLead(",\"utmSource\":\"facebook\",\"utmCampaign\":\"kuz\",\"utmContent\":\"video-2\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        long c = json(publicLead(",\"utmSource\":\"google\",\"utmCampaign\":\"qish\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        long none = json(publicLead("").andExpect(status().isCreated())).at("/data/id").asLong();

        assertThat(ids(admin, "utmSource", "facebook")).containsExactlyInAnyOrder(a, b);
        assertThat(ids(admin, "utmCampaign", "qish")).containsExactly(c);
        assertThat(ids(admin, "utmContent", "video-1", "utmContent", "video-2")).containsExactlyInAnyOrder(a, b);
        assertThat(ids(admin, "utmSource", "facebook", "utmContent", "video-2")).containsExactly(b);
        assertThat(ids(admin)).contains(none);

        JsonNode opts = json(mvc.perform(get("/api/leads/utm-options").with(as(head))).andExpect(status().isOk()));
        Map<String, Long> sources = new LinkedHashMap<>();
        opts.at("/data/sources").forEach(o -> sources.put(o.get("value").asText(), o.get("leads").asLong()));
        assertThat(sources).containsExactly(Map.entry("facebook", 2L), Map.entry("google", 1L));
        assertThat(opts.at("/data/withoutUtm").asLong()).isEqualTo(1);
        List<String> contents = new ArrayList<>();
        opts.at("/data/contents").forEach(o -> contents.add(o.get("value").asText()));
        assertThat(contents).containsExactlyInAnyOrder("video-1", "video-2");
    }

    // ── UTM havolalar ───────────────────────────────────────────────────

    @Test
    void utmLinks_crud_url_duplicate_leadCount_permissions() throws Exception {
        String body = "{\"name\":\"Kuz video 1\",\"baseUrl\":\"https://adizone.uz/kurs?ref=bio&utm_source=old#form\","
            + "\"utmSource\":\"facebook\",\"utmMedium\":\"cpc\",\"utmCampaign\":\"Kuz 2026\","
            + "\"utmContent\":\"Видео №1 & co\",\"utmTerm\":\"ingliz~tili\"}";
        mvc.perform(post("/api/utm-links").with(as(sm)).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());

        JsonNode created = json(mvc.perform(post("/api/utm-links").with(as(head)).contentType(MediaType.APPLICATION_JSON)
            .content(body)).andExpect(status().isCreated()));
        long id = created.at("/data/id").asLong();
        String url = created.at("/data/url").asText();
        assertThat(url).isEqualTo("https://adizone.uz/kurs?ref=bio&utm_source=facebook&utm_medium=cpc"
            + "&utm_campaign=Kuz%202026&utm_content=%D0%92%D0%B8%D0%B4%D0%B5%D0%BE%20%E2%84%961%20%26%20co"
            + "&utm_term=ingliz~tili#form");
        assertThat(UtmUrls.queryParams(url)).containsEntry("utm_content", "Видео №1 & co")
            .containsEntry("utm_campaign", "Kuz 2026").containsEntry("ref", "bio");
        assertThat(created.at("/data/leads").asLong()).isZero();
        assertThat(created.at("/data/createdById").asLong()).isEqualTo(head.getId());

        // Shu havola orqali kelgan lid (registr farqi bilan) — soni 1
        publicLead(",\"landingUrl\":\"" + url.replace("#form", "") + "\"").andExpect(status().isCreated());
        publicLead(",\"utmSource\":\"FACEBOOK\",\"utmMedium\":\"cpc\",\"utmCampaign\":\"kuz 2026\","
            + "\"utmContent\":\"видео №1 & co\"").andExpect(status().isCreated());   // term yo'q — boshqa to'plam
        mvc.perform(get("/api/utm-links/" + id).with(as(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.leads").value(1));

        // Dublikat (registrsiz) — 400
        mvc.perform(post("/api/utm-links").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("Kuz video 1", "Boshqa nom").replace("facebook", "FaceBook")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("utmLink.duplicate"));
        // Validatsiya
        mvc.perform(post("/api/utm-links").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"X\",\"baseUrl\":\"ftp://a.uz\",\"utmSource\":\"a\",\"utmMedium\":\"b\","
                    + "\"utmCampaign\":\"c\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("utmLink.baseUrl.invalid"));
        mvc.perform(post("/api/utm-links").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"X\",\"baseUrl\":\"https://a.uz\",\"utmSource\":\"a\",\"utmMedium\":\" \"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("utmLink.value.required"));

        // PATCH: kreativni almashtirish va arxivlash
        mvc.perform(patch("/api/utm-links/" + id).with(as(head)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"utmContent\":\"video-2\",\"archived\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.archived").value(true))
            .andExpect(jsonPath("$.data.utmContent").value("video-2"))
            .andExpect(jsonPath("$.data.leads").value(0));
        List<Long> active = new ArrayList<>();
        json(mvc.perform(get("/api/utm-links").param("archived", "false").with(as(head))).andExpect(status().isOk()))
            .get("data").forEach(n -> active.add(n.get("id").asLong()));
        assertThat(active).doesNotContain(id);
        List<Long> archived = new ArrayList<>();
        json(mvc.perform(get("/api/utm-links").param("archived", "true").with(as(head))).andExpect(status().isOk()))
            .get("data").forEach(n -> archived.add(n.get("id").asLong()));
        assertThat(archived).contains(id);
    }

    // ── leads-by-utm ────────────────────────────────────────────────────

    @Test
    void leadsByUtm_groupBy_salesOnly_noneLast_permissions() throws Exception {
        publicLead(",\"utmSource\":\"facebook\",\"utmCampaign\":\"Kuz\",\"utmContent\":\"video-1\"")
            .andExpect(status().isCreated());
        publicLead(",\"utmSource\":\"facebook\",\"utmCampaign\":\"kuz\",\"utmContent\":\"video-2\"")
            .andExpect(status().isCreated());
        publicLead(",\"utmSource\":\"google\",\"utmCampaign\":\"qish\",\"utmContent\":\"video-1\"")
            .andExpect(status().isCreated());
        publicLead("").andExpect(status().isCreated());                           // UTM siz sayt lidi — NONE
        long hr = json(publicLead(",\"utmSource\":\"facebook\",\"utmCampaign\":\"vakansiya\"")
            .andExpect(status().isCreated())).at("/data/id").asLong();
        inTx(() -> {                                                                // vakansiya voronkasiga
            Lead l = leadRepository.findById(hr).orElseThrow();
            l.setStatus("VAKANSIYA");
            leadRepository.save(l);
        });
        String today = LocalDate.now().toString();

        JsonNode byCampaign = json(mvc.perform(get("/api/analytics/leads-by-utm").param("from", today).param("to", today)
            .with(as(head))).andExpect(status().isOk()));
        assertThat(byCampaign.at("/data/groupBy").asText()).isEqualTo("campaign");
        assertThat(byCampaign.at("/data/total/leads").asLong()).as("HR lidi sanalmaydi").isEqualTo(4);
        Map<String, Long> rows = new LinkedHashMap<>();
        byCampaign.at("/data/rows").forEach(r -> rows.put(r.get("key").asText(), r.get("leads").asLong()));
        assertThat(rows).containsExactly(Map.entry("Kuz", 2L), Map.entry("qish", 1L), Map.entry("NONE", 1L));
        assertThat(byCampaign.at("/data/rows/0/source").asText()).isEqualTo("facebook");
        assertThat(byCampaign.at("/data/rows/0/conversionPercent").decimalValue().signum()).isZero();

        JsonNode byContent = json(mvc.perform(get("/api/analytics/leads-by-utm").param("from", today).param("to", today)
            .param("groupBy", "content").with(as(admin))).andExpect(status().isOk()));
        Map<String, Long> contentRows = new LinkedHashMap<>();
        byContent.at("/data/rows").forEach(r -> contentRows.put(r.get("key").asText(), r.get("leads").asLong()));
        assertThat(contentRows).containsExactly(Map.entry("video-1", 2L), Map.entry("video-2", 1L),
            Map.entry("NONE", 1L));

        JsonNode hrReport = json(mvc.perform(get("/api/analytics/leads-by-utm").param("from", today).param("to", today)
            .param("groupBy", "source").param("pipelineId", "HR").with(as(admin))).andExpect(status().isOk()));
        assertThat(hrReport.at("/data/total/leads").asLong()).isEqualTo(1);
        assertThat(hrReport.at("/data/rows/0/key").asText()).isEqualTo("facebook");

        mvc.perform(get("/api/analytics/leads-by-utm").param("groupBy", "ad").with(as(admin)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("analytics.utm.groupBy.invalid"));
        mvc.perform(get("/api/analytics/leads-by-utm").with(as(sm))).andExpect(status().isForbidden());
    }
}
