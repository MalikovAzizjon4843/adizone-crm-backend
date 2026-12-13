package com.crm.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Audit moduli ({@code audit_logs.module}) — superadmin filtri uchun bo'lim nomi.
 *
 * <p>Ikki manba: so'rov yo'li ({@link #fromPath}) va obyekt turi ({@link #fromEntityType}). Ikkinchisi so'rovsiz
 * {@code @Audited} yozuvlari (fon job'lari) va V99 dan oldingi yozuvlar uchun: ular {@code module} siz, lekin
 * {@code entity_type} bo'yicha filtrda o'z moduliga tushadi ({@link #entityTypesOf}).
 */
public final class AuditModules {

    public static final String OTHER = "other";

    /** {@code /api/<segment>/...} → modul. */
    private static final Map<String, String> SEGMENTS = new LinkedHashMap<>();

    /** Ikki qismli: {@code /api/admin/<x>}, {@code /api/app/<x>}, {@code /api/import/<x>}, {@code /api/finance/<x>}. */
    private static final Map<String, String> NESTED = new LinkedHashMap<>();

    /** Obyekt turi → modul. */
    private static final Map<String, String> ENTITY_TYPES = new LinkedHashMap<>();

    /** Birinchi segmenti umumiy bo'lgan yo'llar — modul ikkinchi segmentdan ({@link #NESTED}). */
    private static final Set<String> PREFIXES = Set.of("admin", "app", "import", "finance");

    static {
        seg("students", "students");
        seg("parents", "students");
        seg("payments", "payments");
        seg("cash-registers", "cash");
        seg("cash-handovers", "cash");
        seg("cash-categories", "cash");
        seg("expenses", "expenses");
        seg("payroll", "payroll");
        seg("bonus-penalties", "payroll");
        seg("salary-rules", "payroll");
        seg("groups", "groups");
        seg("promotions", "groups");
        seg("holidays", "groups");
        seg("classrooms", "academic");
        seg("courses", "academic");
        seg("classes", "academic");
        seg("sections", "academic");
        seg("subjects", "academic");
        seg("timetable", "academic");
        seg("study-levels", "academic");
        seg("attendance", "attendance");
        seg("leads", "leads");
        seg("lead-stages", "leads");
        seg("meta", "leads");
        seg("tasks", "tasks");
        seg("settings", "settings");
        seg("users", "users");
        seg("roles", "users");
        seg("auth", "auth");
        seg("calls", "calls");
        seg("books", "books");
        seg("appeals", "appeals");
        seg("exams", "exams");
        seg("leaves", "leaves");
        seg("substitutions", "leaves");
        seg("contracts", "contracts");
        seg("contract-templates", "contracts");
        seg("teachers", "teachers");
        seg("teacher", "teachers");
        seg("notices", "notices");
        seg("notifications", "notices");
        seg("chat", "chat");
        seg("homework", "homework");
        seg("files", "files");
        seg("app-link-requests", "miniapp");
        seg("absence-notices", "miniapp");
        seg("telegram", "telegram");
        seg("audit-logs", "audit");
        seg("audit", "audit");
        seg("dashboard", "dashboard");
        seg("analytics", "dashboard");
        seg("marketing", "dashboard");

        nested("admin/billing", "payments");
        nested("admin/repair", "admin");
        nested("admin/dashboard", "dashboard");
        nested("admin/meta", "leads");
        nested("admin/telegram", "telegram");
        nested("app/auth", "auth");
        nested("app/appeals", "appeals");
        nested("app/chats", "chat");
        nested("app/teacher", "attendance");
        nested("import/students", "students");
        nested("import/teachers", "teachers");
        nested("import/template", "students");
        nested("finance/expenses", "expenses");

        type("Student", "students");
        type("Parent", "students");
        type("Payment", "payments");
        type("BillingPeriod", "payments");
        type("Balance", "payments");
        type("CashRegister", "cash");
        type("CashTransaction", "cash");
        type("CashHandover", "cash");
        type("CashCategory", "cash");
        type("Expense", "expenses");
        type("Income", "expenses");
        type("Payroll", "payroll");
        type("BonusPenalty", "payroll");
        type("SalaryRule", "payroll");
        type("Group", "groups");
        type("StudentGroup", "groups");
        type("LessonException", "groups");
        type("Holiday", "groups");
        type("Promotion", "groups");
        type("Attendance", "attendance");
        type("AttendanceUnlockRequest", "attendance");
        type("Lead", "leads");
        type("LeadStage", "leads");
        type("LeadRejectReason", "leads");
        type("LeadNote", "leads");
        type("Task", "tasks");
        type("Settings", "settings");
        type("User", "users");
        type("Role", "users");
        type("BookItem", "books");
        type("BookReceipt", "books");
        type("BookSale", "books");
        type("BookGift", "books");
        type("Book", "books");
        type("Appeal", "appeals");
        type("Exam", "exams");
        type("ExamRegistration", "exams");
        type("ExamResult", "exams");
        type("Leave", "leaves");
        type("LessonSubstitution", "leaves");
        type("Contract", "contracts");
        type("ContractTemplate", "contracts");
        type("Teacher", "teachers");
        type("Notice", "notices");
        type("AppLinkRequest", "miniapp");
        type("Telegram", "telegram");
    }

    private AuditModules() {
    }

    private static void seg(String segment, String module) {
        SEGMENTS.put(segment, module);
    }

    private static void nested(String segments, String module) {
        NESTED.put(segments, module);
    }

    private static void type(String entityType, String module) {
        ENTITY_TYPES.put(entityType, module);
    }

    /**
     * {@code /api/students/{id}/freeze} → {@code students}. Noma'lum birinchi segment — o'zi (kichik harf),
     * {@code /api} dan tashqarisi — {@link #OTHER}.
     */
    public static String fromPath(String path) {
        if (path == null) {
            return OTHER;
        }
        String[] parts = path.split("/");
        // "", "api", seg0, seg1, ...
        if (parts.length < 3 || !"api".equals(parts[1]) || parts[2].isBlank()) {
            return OTHER;
        }
        String first = parts[2].toLowerCase(Locale.ROOT);
        if (PREFIXES.contains(first)) {
            String second = parts.length > 3 ? parts[3].toLowerCase(Locale.ROOT) : "";
            String mapped = NESTED.get(first + "/" + second);
            if (mapped != null) {
                return mapped;
            }
            if ("app".equals(first)) {
                return "miniapp";
            }
            if ("finance".equals(first)) {
                return "finance";
            }
            if ("admin".equals(first)) {
                return "admin";
            }
        }
        String mapped = SEGMENTS.get(first);
        return mapped != null ? mapped : first;
    }

    /** {@code Payment} → {@code payments}; {@code Book*} → {@code books}; noma'lum — null. */
    public static String fromEntityType(String entityType) {
        if (entityType == null || entityType.isBlank()) {
            return null;
        }
        String mapped = ENTITY_TYPES.get(entityType);
        if (mapped != null) {
            return mapped;
        }
        if (entityType.startsWith("Book")) {
            return "books";
        }
        if (entityType.startsWith("Cash")) {
            return "cash";
        }
        if (entityType.startsWith("Lead")) {
            return "leads";
        }
        return null;
    }

    /** Modulga tegishli obyekt turlari — {@code module} siz (eski) yozuvlarni filtrda topish uchun. */
    public static List<String> entityTypesOf(String module) {
        List<String> types = new ArrayList<>();
        if (module == null) {
            return types;
        }
        ENTITY_TYPES.forEach((type, m) -> {
            if (m.equals(module)) {
                types.add(type);
            }
        });
        return types;
    }

    /** Saqlangan modul, bo'lmasa obyekt turidan, bo'lmasa {@link #OTHER}. */
    public static String effective(String module, String entityType) {
        if (module != null && !module.isBlank()) {
            return module;
        }
        String byType = fromEntityType(entityType);
        return byType != null ? byType : OTHER;
    }
}
