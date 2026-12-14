package com.crm.util;

import com.crm.exception.CodedException;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * UTM yordamchilari (V101): qiymatni tozalash, sayt {@code landing_url} idan UTM / klik ID ni o'qish, tayyor havola
 * qurish (to'g'ri percent-encoding), {@code first_seen_at} ni o'qish.
 *
 * <p>Havola qurishda bazaviy URL ning mavjud so'rov parametrlari va {@code #fragment} saqlanadi, eski {@code utm_*}
 * parametrlari almashtiriladi. Qiymatlar RFC 3986 bo'yicha kodlanadi: bo'sh joy — {@code %20} ({@code +} emas),
 * kirill — UTF-8 baytlari.
 */
public final class UtmUrls {

    public static final List<String> UTM_KEYS =
        List.of("utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term");

    /** Klik identifikatorlari — birinchi topilgani {@code click_id} ga. */
    public static final List<String> CLICK_ID_KEYS = List.of("fbclid", "gclid", "yclid", "ttclid", "msclkid");

    private static final Set<String> SCHEMES = Set.of("http", "https");

    private UtmUrls() {
    }

    /** Bo'shliqlar qisqartiriladi, boshqaruv belgilari olib tashlanadi; bo'sh — null. Uzun — {@code max} gacha. */
    public static String clean(String raw, int max) {
        if (raw == null) {
            return null;
        }
        String t = raw.replaceAll("\\p{Cntrl}", " ").trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) {
            return null;
        }
        return t.length() > max ? t.substring(0, max) : t;
    }

    /** Majburiy bo'lmagan http(s) URL: bo'sh — null; boshqa sxema yoki buzuq URL — 400 {@code code}. */
    public static String httpUrlOrNull(String raw, String code) {
        String t = raw != null ? raw.trim() : null;
        if (t == null || t.isEmpty()) {
            return null;
        }
        if (t.chars().anyMatch(Character::isISOControl)) {
            throw CodedException.badRequest(code);
        }
        try {
            URI uri = new URI(t.replace(" ", "%20"));
            String scheme = uri.getScheme();
            if (scheme == null || !SCHEMES.contains(scheme.toLowerCase(Locale.ROOT)) || uri.getHost() == null) {
                throw CodedException.badRequest(code);
            }
        } catch (URISyntaxException e) {
            throw CodedException.badRequest(code);
        }
        return t;
    }

    /** URL so'rov qatori parametrlari (birinchi qiymat, dekodlangan); buzuq URL — bo'sh. */
    public static Map<String, String> queryParams(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        if (url == null) {
            return out;
        }
        int q = url.indexOf('?');
        if (q < 0) {
            return out;
        }
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = decode(eq >= 0 ? pair.substring(0, eq) : pair).toLowerCase(Locale.ROOT);
            String v = eq >= 0 ? decode(pair.substring(eq + 1)) : "";
            out.putIfAbsent(k, v);
        }
        return out;
    }

    /**
     * Tayyor havola: {@code base} + UTM parametrlari ({@code null} qiymat — qo'shilmaydi). Bazadagi boshqa
     * parametrlar va fragment saqlanadi; bazadagi {@code utm_*} lar tashlanadi.
     */
    public static String build(String base, Map<String, String> utm) {
        String url = base.trim();
        String fragment = "";
        int hash = url.indexOf('#');
        if (hash >= 0) {
            fragment = url.substring(hash);
            url = url.substring(0, hash);
        }
        String path = url;
        List<String> kept = new ArrayList<>();
        int q = url.indexOf('?');
        if (q >= 0) {
            path = url.substring(0, q);
            for (String pair : url.substring(q + 1).split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String k = decode(eq >= 0 ? pair.substring(0, eq) : pair).toLowerCase(Locale.ROOT);
                if (!UTM_KEYS.contains(k)) {
                    kept.add(pair);
                }
            }
        }
        List<String> params = new ArrayList<>(kept);
        utm.forEach((k, v) -> {
            if (v != null && !v.isBlank()) {
                params.add(encode(k) + "=" + encode(v));
            }
        });
        return path + (params.isEmpty() ? "" : "?" + String.join("&", params)) + fragment;
    }

    /** RFC 3986: {@code URLEncoder} ning {@code +} i {@code %20} ga, {@code ~} saqlanadi. */
    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("%7E", "~");
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    /** Log uchun: faqat host (so'rov qatori — klik ID va shaxsiy parametrlar — yozilmaydi). */
    public static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            return new URI(url.trim().replace(" ", "%20")).getHost();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /**
     * {@code first_seen_at}: zonali ({@code ...Z}, {@code +05:00}) — {@code zone} vaqtiga o'tkaziladi; zonasiz — shu
     * zonadagi vaqt deb olinadi. Bo'sh — null; buzuq — 400 {@code code}. Kelajak — {@code now} ga tushiriladi.
     */
    public static LocalDateTime parseFirstSeen(String raw, ZoneId zone, LocalDateTime now, String code) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String t = raw.trim();
        LocalDateTime value;
        try {
            value = OffsetDateTime.parse(t).atZoneSameInstant(zone).toLocalDateTime();
        } catch (DateTimeParseException e1) {
            try {
                value = LocalDateTime.ofInstant(Instant.parse(t), zone);
            } catch (DateTimeParseException e2) {
                try {
                    value = LocalDateTime.parse(t);
                } catch (DateTimeParseException e3) {
                    throw CodedException.badRequest(code);
                }
            }
        }
        return value.isAfter(now) ? now : value;
    }
}
