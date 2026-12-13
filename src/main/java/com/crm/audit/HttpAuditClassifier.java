package com.crm.audit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * So'rovdan audit maydonlari: yo'l shabloni, amal, obyekt turi va ID. Sof funksiyalar (Spring'siz) — testlanadi.
 *
 * <p>Amal (metod va yo'ldan):
 * <ul>
 *   <li>eksport GET — {@code EXPORT}; {@code /api/auth/login} — {@code LOGIN};</li>
 *   <li>DELETE — {@code DELETE}; PUT/PATCH — {@code UPDATE};</li>
 *   <li>POST: oxirgi segment fe'l bo'lsa ({@code cancel}, {@code approve}, {@code freeze}, {@code bulk-*}, ...) —
 *       {@code OTHER}, {@code *delete*} / {@code remove*} — {@code DELETE}, {@code /api/admin/**} — {@code OTHER},
 *       qolgani — {@code CREATE}.</li>
 * </ul>
 */
public final class HttpAuditClassifier {

    public static final String OTHER = "OTHER";

    /** POST ning oxirgi segmenti shulardan biri bo'lsa — yaratish emas, amal ({@code OTHER}). */
    private static final Set<String> VERBS = Set.of(
        "cancel", "approve", "reject", "apply", "accept", "accept-offer", "sign", "complete", "read", "read-all",
        "ack", "sync", "heartbeat", "logout", "refresh", "preview", "validate", "dry-run", "calculate-payment",
        "recalculate", "generate", "convert", "promote", "assign", "reassign", "postpone", "freeze", "unfreeze",
        "transfer", "transfer-group", "transfer-students", "balance-adjust", "balance-transfer", "refund-payout",
        "pay", "retry", "subscribe", "backfill", "set-webhook", "unlink", "reorder", "mark", "ensure-profile",
        "sync-from-users", "reset-password", "register", "accrue", "refresh-snapshots", "revert-sg", "apply-sg",
        "execute", "import", "status", "pin", "snapshots", "link", "register-student", "remove-student");

    /** Yo'l o'zgaruvchisi nomi → obyekt turi ({@code {enrollmentId}} → StudentGroup). */
    private static final Map<String, String> VAR_TYPES = Map.ofEntries(
        Map.entry("enrollment", "StudentGroup"),
        Map.entry("sg", "StudentGroup"),
        Map.entry("reg", "ExamRegistration"),
        Map.entry("result", "ExamResult"),
        Map.entry("submission", "HomeworkSubmission"),
        Map.entry("form", "MetaForm"),
        Map.entry("from", "Group"),
        Map.entry("period", "BillingPeriod"));

    /** Ko'plik → birlik qoidasiga tushmaydiganlar. */
    private static final Map<String, String> SEGMENT_TYPES = Map.ofEntries(
        Map.entry("leaves", "Leave"),
        Map.entry("settings", "Settings"),
        Map.entry("attendance", "Attendance"),
        Map.entry("payroll", "Payroll"),
        Map.entry("homework", "Homework"),
        Map.entry("timetable", "Timetable"),
        Map.entry("auth", "User"),
        Map.entry("me", "User"),
        Map.entry("chat", "Conversation"),
        Map.entry("bonus-penalties", "BonusPenalty"),
        Map.entry("cash-handovers", "CashHandover"),
        Map.entry("app-link-requests", "AppLinkRequest"),
        Map.entry("classes", "SchoolClass"),
        Map.entry("analytics", "Analytics"));

    private static final Pattern NUMERIC = Pattern.compile("\\d+");
    private static final Pattern OPAQUE = Pattern.compile("[0-9a-fA-F-]{16,}|[A-Za-z0-9_-]{32,}");

    private HttpAuditClassifier() {
    }

    /** Sinflangan so'rov. {@code entityId} — yo'ldagi oxirgi raqamli o'zgaruvchi. */
    public record Classification(String path, String module, String action, String entityType, Long entityId) {
    }

    /**
     * @param method     HTTP metod
     * @param pattern    Spring yo'l shabloni ({@code /api/students/{id:\d+}}); null — handler topilmagan (403/404)
     * @param uri        haqiqiy yo'l (kontekstsiz, query'siz)
     * @param uriVars    shablon o'zgaruvchilari qiymati (null mumkin)
     * @param export     eksport GET'i
     */
    public static Classification classify(String method, String pattern, String uri, Map<String, String> uriVars,
                                          boolean export) {
        String m = method == null ? "" : method.toUpperCase(Locale.ROOT);
        String template = pattern != null ? normalizePattern(pattern) : templateFromUri(uri);
        List<String> segments = segments(template);
        String action = action(m, template, segments, export);

        String entityType = null;
        Long entityId = null;
        for (int i = segments.size() - 1; i >= 0; i--) {
            String seg = segments.get(i);
            if (!isVar(seg)) {
                continue;
            }
            String name = seg.substring(1, seg.length() - 1);
            Long value = valueOf(name, i, uri, uriVars);
            if (value == null) {
                continue;
            }
            entityId = value;
            entityType = typeForVar(name, i > 0 ? segments.get(i - 1) : null);
            break;
        }
        if (entityType == null) {
            entityType = typeForCollection(segments);
        }
        return new Classification(template, AuditModules.fromPath(template), action, entityType, entityId);
    }

    static String action(String method, String template, List<String> segments, boolean export) {
        if (export) {
            return AuditAction.EXPORT;
        }
        if ("/api/auth/login".equals(template) || "/api/app/auth".equals(template)) {
            return AuditAction.LOGIN;
        }
        switch (method) {
            case "DELETE":
                return AuditAction.DELETE;
            case "PUT":
            case "PATCH":
                return AuditAction.UPDATE;
            case "POST":
                break;
            case "GET":
                return AuditAction.EXPORT;
            default:
                return OTHER;
        }
        String last = segments.isEmpty() ? "" : segments.get(segments.size() - 1).toLowerCase(Locale.ROOT);
        if (isVar(last)) {
            return AuditAction.CREATE;
        }
        if (last.contains("delete") || last.startsWith("remove")) {
            return AuditAction.DELETE;
        }
        if (last.contains("export")) {
            return AuditAction.EXPORT;
        }
        if (VERBS.contains(last) || last.startsWith("bulk") || last.endsWith(".xlsx")
                || (segments.size() > 1 && "admin".equals(segments.get(1)))) {
            return OTHER;
        }
        return AuditAction.CREATE;
    }

    /** {@code {id:\d+}} → {@code {id}}; ichma-ich qavslar ({@code \d{2}}) ham to'g'ri. */
    public static String normalizePattern(String pattern) {
        StringBuilder out = new StringBuilder(pattern.length());
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            if (c != '{') {
                out.append(c);
                i++;
                continue;
            }
            int depth = 0;
            int j = i;
            int colon = -1;
            for (; j < pattern.length(); j++) {
                char d = pattern.charAt(j);
                if (d == '{') {
                    depth++;
                } else if (d == '}') {
                    depth--;
                    if (depth == 0) {
                        break;
                    }
                } else if (d == ':' && depth == 1 && colon < 0) {
                    colon = j;
                }
            }
            int end = Math.min(j, pattern.length());
            String name = pattern.substring(i + 1, colon > 0 ? colon : end);
            out.append('{').append(name).append('}');
            i = end + 1;
        }
        return trim(out.toString());
    }

    /** Handler topilmagan so'rov: raqamli segment → {@code {id}}, uzun token → {@code {key}}. */
    public static String templateFromUri(String uri) {
        if (uri == null) {
            return null;
        }
        String[] parts = uri.split("/");
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            out.append('/');
            if (NUMERIC.matcher(p).matches()) {
                out.append("{id}");
            } else if (OPAQUE.matcher(p).matches()) {
                out.append("{key}");
            } else {
                out.append(p);
            }
        }
        return trim(out.length() == 0 ? "/" : out.toString());
    }

    private static String trim(String path) {
        return path != null && path.length() > 255 ? path.substring(0, 255) : path;
    }

    private static List<String> segments(String template) {
        List<String> list = new ArrayList<>();
        if (template == null) {
            return list;
        }
        for (String p : template.split("/")) {
            if (!p.isEmpty()) {
                list.add(p);
            }
        }
        return list;
    }

    private static boolean isVar(String seg) {
        return seg.length() > 2 && seg.charAt(0) == '{' && seg.charAt(seg.length() - 1) == '}';
    }

    /** Qiymat: shablon o'zgaruvchilaridan, bo'lmasa haqiqiy yo'lning shu indeksidagi segmentidan. */
    private static Long valueOf(String name, int index, String uri, Map<String, String> uriVars) {
        String raw = uriVars != null ? uriVars.get(name) : null;
        if (raw == null && uri != null) {
            List<String> real = segments(uri);
            raw = index < real.size() ? real.get(index) : null;
        }
        if (raw == null || !NUMERIC.matcher(raw).matches() || raw.length() > 18) {
            return null;
        }
        return Long.parseLong(raw);
    }

    private static String typeForVar(String name, String previous) {
        if (!"id".equals(name) && name.endsWith("Id") && name.length() > 2) {
            String prefix = name.substring(0, name.length() - 2);
            String mapped = VAR_TYPES.get(prefix);
            return mapped != null ? mapped : capitalize(prefix);
        }
        if (previous != null && !isVar(previous)) {
            return typeForSegment(previous);
        }
        return null;
    }

    /** ID siz so'rov (yaratish): {@code /api/<x>} (yoki {@code /api/admin|app|import/<x>}) dan. */
    private static String typeForCollection(List<String> segments) {
        if (segments.size() < 2) {
            return null;
        }
        int idx = 1;
        String first = segments.get(1);
        if (("admin".equals(first) || "app".equals(first) || "import".equals(first) || "finance".equals(first))
                && segments.size() > 2) {
            idx = 2;
        }
        String seg = segments.get(idx);
        return isVar(seg) ? null : typeForSegment(seg);
    }

    /** {@code bonus-penalties} → BonusPenalty, {@code cash-registers} → CashRegister, {@code students} → Student. */
    static String typeForSegment(String segment) {
        String s = segment.toLowerCase(Locale.ROOT);
        String mapped = SEGMENT_TYPES.get(s);
        if (mapped != null) {
            return mapped;
        }
        StringBuilder out = new StringBuilder();
        String[] words = s.split("-");
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (i == words.length - 1) {
                w = singular(w);
            }
            out.append(capitalize(w));
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static String singular(String w) {
        if (w.endsWith("ies") && w.length() > 3) {
            return w.substring(0, w.length() - 3) + "y";
        }
        if (w.endsWith("sses") || w.endsWith("xes")) {
            return w.substring(0, w.length() - 2);
        }
        if (w.endsWith("s") && !w.endsWith("ss") && w.length() > 1) {
            return w.substring(0, w.length() - 1);
        }
        return w;
    }

    private static String capitalize(String w) {
        if (w == null || w.isEmpty()) {
            return "";
        }
        return Character.toUpperCase(w.charAt(0)) + w.substring(1);
    }
}
