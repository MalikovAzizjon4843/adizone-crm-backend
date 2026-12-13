package com.crm.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * So'rov qisqa mazmuni — {@code audit_logs.request_summary} (JSON, ≤ {@code maxBytes}, standart 2 KB).
 *
 * <pre>
 * {"params": {...}, "body": {...}, "files": [{"field","name","size"}], "error": {"status","code","message"}}
 * </pre>
 * Body kalitlari va QISQA qiymatlar (uzun matn qirqiladi, katta massiv — faqat soni). Maxfiy maydonlar
 * ({@link #isSensitiveKey}) qiymati hech qachon yozilmaydi — {@value #MASK}. JWT ko'rinishidagi qiymat ham niqoblanadi.
 * Sig'masa — bosqichma-bosqich qisqartiriladi (qisqaroq qiymatlar → faqat kalitlar → kalitlar ro'yxati qirqiladi).
 */
public final class RequestSummaries {

    public static final String MASK = "***";
    public static final int DEFAULT_MAX_BYTES = 2048;

    /** Kalit (kichik harf, {@code _} va {@code -} siz) shulardan birini O'Z ICHIGA olsa — niqoblanadi. */
    private static final List<String> SENSITIVE_PARTS = List.of(
        "password", "passwd", "parol", "token", "secret", "otp", "passport", "authorization", "apikey",
        "cardnumber", "cardno", "cardpan", "cardexp", "cardholder", "cvv", "cvc", "initdata", "signature",
        "pinfl", "jshshir", "cookie", "session", "credential", "privatekey");

    /** Kalit aynan shulardan biri bo'lsa — niqoblanadi. */
    private static final Set<String> SENSITIVE_EXACT = Set.of(
        "pin", "code", "card", "pan", "hash", "auth", "key", "smscode", "otpcode", "verificationcode",
        "confirmcode", "confirmationcode", "authcode", "pincode");

    private record Level(int maxString, int maxDepth, int maxArray, boolean keysOnly) {
    }

    private static final List<Level> LEVELS = List.of(
        new Level(120, 3, 10, false),
        new Level(40, 2, 3, false),
        new Level(16, 1, 0, false),
        new Level(0, 1, 0, true));

    private RequestSummaries() {
    }

    /** Yuklangan fayl — faqat nomi va hajmi. */
    public record FilePart(String field, String name, long size) {
    }

    /** Xato javobi (status ≥ 400) — kod va qisqa xabar. */
    public record ErrorInfo(int status, String code, String message) {
    }

    /**
     * Kalit maxfiymi. Registr va {@code _}/{@code -} ahamiyatsiz: {@code new_password}, {@code refreshToken},
     * {@code card-number}, {@code X-Api-Key} — maxfiy; {@code cardAmount}, {@code pinned} — yo'q.
     */
    public static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String k = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(".", "");
        if (SENSITIVE_EXACT.contains(k)) {
            return true;
        }
        for (String part : SENSITIVE_PARTS) {
            if (k.contains(part)) {
                return true;
            }
        }
        // ...Pin / ...Code (newPin, smsCode) — lekin stageCode, categoryCode emas (domen kodlari)
        return k.endsWith("pin") || k.endsWith("smscode") || k.endsWith("verifycode")
            || k.endsWith("verificationcode");
    }

    /** JWT ({@code eyJ...}) yoki "Bearer ..." ko'rinishidagi qiymat — kalit nomidan qat'i nazar niqoblanadi. */
    static boolean looksSecretValue(String v) {
        if (v == null) {
            return false;
        }
        String t = v.trim();
        return (t.startsWith("eyJ") && t.length() > 30 && t.indexOf('.') > 0)
            || t.regionMatches(true, 0, "Bearer ", 0, 7);
    }

    /**
     * @param params  query va forma parametrlari (null mumkin)
     * @param body    JSON body baytlari (null / bo'sh — yo'q)
     * @param bodyTruncated body kesh chegarasidan oshdi
     * @param contentType so'rov Content-Type
     * @param files   yuklangan fayllar (null mumkin)
     * @param error   xato (null — muvaffaqiyatli)
     * @return JSON yoki null (yoziladigan hech narsa yo'q)
     */
    public static String build(ObjectMapper mapper, Map<String, String[]> params, byte[] body, boolean bodyTruncated,
                               String contentType, List<FilePart> files, ErrorInfo error, int maxBytes) {
        int limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        JsonNode bodyNode = null;
        Map<String, Object> bodyMeta = null;
        if (body != null && body.length > 0) {
            if (isJson(contentType) && !bodyTruncated) {
                try {
                    bodyNode = mapper.readTree(body);
                } catch (Exception e) {
                    bodyMeta = meta(contentType, body.length, false, true);
                }
            } else if (!isForm(contentType)) {
                bodyMeta = meta(contentType, body.length, bodyTruncated, false);
            }
        }
        if (params == null && bodyNode == null && bodyMeta == null && (files == null || files.isEmpty())
                && error == null) {
            return null;
        }
        String last = null;
        for (Level level : LEVELS) {
            Map<String, Object> out = assemble(params, bodyNode, bodyMeta, files, error, level);
            if (out.isEmpty()) {
                return null;
            }
            last = write(mapper, out);
            if (last != null && bytes(last) <= limit) {
                return last;
            }
        }
        return fallback(mapper, params, bodyNode, error, limit);
    }

    private static Map<String, Object> assemble(Map<String, String[]> params, JsonNode bodyNode,
                                                Map<String, Object> bodyMeta, List<FilePart> files,
                                                ErrorInfo error, Level level) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (params != null && !params.isEmpty()) {
            Map<String, Object> p = new LinkedHashMap<>();
            params.forEach((k, v) -> p.put(k, paramValue(k, v, level)));
            out.put("params", p);
        }
        if (bodyNode != null && !bodyNode.isMissingNode() && !bodyNode.isNull()) {
            out.put("body", node(null, bodyNode, 0, level));
        } else if (bodyMeta != null) {
            out.put("body", bodyMeta);
        }
        if (files != null && !files.isEmpty()) {
            List<Object> list = new ArrayList<>();
            int max = level.keysOnly() ? 3 : 10;
            for (FilePart f : files) {
                if (list.size() >= max) {
                    list.add(Map.of("more", files.size() - max));
                    break;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("field", f.field());
                m.put("name", cut(f.name(), level.keysOnly() ? 40 : 120));
                m.put("size", f.size());
                list.add(m);
            }
            out.put("files", list);
        }
        if (error != null) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("status", error.status());
            if (error.code() != null) {
                e.put("code", cut(error.code(), 80));
            }
            if (error.message() != null) {
                e.put("message", cut(error.message(), level.keysOnly() ? 80 : 200));
            }
            out.put("error", e);
        }
        return out;
    }

    private static Object paramValue(String key, String[] values, Level level) {
        if (isSensitiveKey(key)) {
            return MASK;
        }
        if (values == null || values.length == 0) {
            return null;
        }
        if (level.keysOnly()) {
            return values.length == 1 ? cut(mask(values[0]), 16) : values.length;
        }
        if (values.length == 1) {
            return cut(mask(values[0]), level.maxString());
        }
        List<Object> list = new ArrayList<>();
        for (String v : values) {
            if (list.size() >= Math.max(level.maxArray(), 1)) {
                list.add("…+" + (values.length - list.size()));
                break;
            }
            list.add(cut(mask(v), level.maxString()));
        }
        return list;
    }

    private static Object node(String key, JsonNode n, int depth, Level level) {
        if (key != null && isSensitiveKey(key)) {
            return MASK;
        }
        if (n == null || n.isNull()) {
            return null;
        }
        if (n.isObject()) {
            if (depth >= level.maxDepth()) {
                return Map.of("keys", n.size());
            }
            Map<String, Object> m = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = n.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                m.put(e.getKey(), node(e.getKey(), e.getValue(), depth + 1, level));
            }
            return m;
        }
        if (n.isArray()) {
            if (level.keysOnly() || level.maxArray() == 0 || depth >= level.maxDepth()) {
                return Map.of("items", n.size());
            }
            List<Object> list = new ArrayList<>();
            for (JsonNode item : n) {
                if (list.size() >= level.maxArray()) {
                    list.add("…+" + (n.size() - list.size()));
                    break;
                }
                list.add(node(null, item, depth + 1, level));
            }
            return list;
        }
        if (level.keysOnly()) {
            return n.isTextual() ? "s" : n.isNumber() ? "n" : n.isBoolean() ? n.booleanValue() : "?";
        }
        if (n.isTextual()) {
            return cut(mask(n.textValue()), level.maxString());
        }
        if (n.isNumber()) {
            return n.numberValue();
        }
        if (n.isBoolean()) {
            return n.booleanValue();
        }
        return cut(n.asText(), level.maxString());
    }

    /** Oxirgi chora: faqat bo'lim va kalit nomlari, sig'guncha. */
    private static String fallback(ObjectMapper mapper, Map<String, String[]> params, JsonNode bodyNode,
                                   ErrorInfo error, int limit) {
        List<String> keys = new ArrayList<>();
        if (params != null) {
            params.keySet().forEach(k -> keys.add("params." + k));
        }
        if (bodyNode != null && bodyNode.isObject()) {
            bodyNode.fieldNames().forEachRemaining(k -> keys.add("body." + k));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("truncated", true);
        if (error != null) {
            out.put("error", Map.of("status", error.status()));
        }
        List<String> kept = new ArrayList<>();
        out.put("keys", kept);
        for (String k : keys) {
            kept.add(cut(k, 60));
            String s = write(mapper, out);
            if (s == null || bytes(s) > limit) {
                kept.remove(kept.size() - 1);
                break;
            }
        }
        return write(mapper, out);
    }

    private static Map<String, Object> meta(String contentType, int length, boolean truncated, boolean invalid) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contentType", cut(contentType, 60));
        m.put("bytes", length);
        if (truncated) {
            m.put("truncated", true);
        }
        if (invalid) {
            m.put("invalidJson", true);
        }
        return m;
    }

    private static String mask(String v) {
        return looksSecretValue(v) ? MASK : v;
    }

    private static String cut(String v, int max) {
        if (v == null) {
            return null;
        }
        if (max <= 0) {
            return "";
        }
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }

    private static boolean isJson(String contentType) {
        return contentType == null || contentType.toLowerCase(Locale.ROOT).contains("json");
    }

    private static boolean isForm(String contentType) {
        return contentType != null
            && contentType.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded");
    }

    private static String write(ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
