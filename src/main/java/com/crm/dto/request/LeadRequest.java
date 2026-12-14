package com.crm.dto.request;

import com.crm.config.PhoneDeserializer;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Ochiq sayt formasi — {@code POST /api/leads/public}.
 *
 * <p>V101 UTM atributsiyasi: hamma maydon ixtiyoriy, camelCase yoki snake_case ({@code utm_source}). UTM berilmasa
 * {@code landingUrl} so'rov qatoridan olinadi ({@code utm_*}, {@code fbclid}/{@code gclid}/{@code yclid}).
 * Uzunlik chegarasidan oshsa — 400 ({@code lead.utm.tooLong}); URL faqat http(s) — 400 {@code lead.utm.urlInvalid};
 * {@code firstSeenAt} — ISO-8601 (zonali yoki Toshkent vaqti) — 400 {@code lead.utm.firstSeenAtInvalid}.
 */
@Data
public class LeadRequest {

    public static final int UTM_MAX = 255;
    public static final int URL_MAX = 2048;

    @NotBlank(message = "{lead.fullName.required}")
    private String fullName;

    @NotBlank(message = "{lead.phone.required}")
    @JsonDeserialize(using = PhoneDeserializer.class)
    private String phone;

    @JsonDeserialize(using = PhoneDeserializer.class)
    private String parentPhone;

    private String address;
    private String course;
    private String format;
    private String source;
    private String notes;

    // ── UTM (V101) ──────────────────────────────────────────────────────
    @JsonAlias(value = {"utm_source"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String utmSource;

    @JsonAlias(value = {"utm_medium"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String utmMedium;

    @JsonAlias(value = {"utm_campaign"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String utmCampaign;

    /** Kreativ nomi. */
    @JsonAlias(value = {"utm_content"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String utmContent;

    @JsonAlias(value = {"utm_term"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String utmTerm;

    /** Klik identifikatori; berilmasa {@code fbclid} / {@code gclid} dan. */
    @JsonAlias(value = {"click_id"})
    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String clickId;

    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String fbclid;

    @Size(max = UTM_MAX, message = "{lead.utm.tooLong}")
    private String gclid;

    @JsonAlias(value = {"landing_url"})
    @Size(max = URL_MAX, message = "{lead.utm.tooLong}")
    private String landingUrl;

    @JsonAlias(value = {"referer"})
    @Size(max = URL_MAX, message = "{lead.utm.tooLong}")
    private String referrer;

    /** ISO-8601: {@code 2026-12-14T09:30:00Z}, {@code 2026-12-14T14:30:00+05:00} yoki {@code 2026-12-14T14:30:00}. */
    @JsonAlias(value = {"first_seen_at"})
    @Size(max = 40, message = "{lead.utm.tooLong}")
    private String firstSeenAt;
}
