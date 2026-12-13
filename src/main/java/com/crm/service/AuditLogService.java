package com.crm.service;

import com.crm.audit.AuditModules;
import com.crm.audit.AuditProperties;
import com.crm.audit.AuditSource;
import com.crm.dto.response.AuditLogResponse;
import com.crm.dto.response.PageResponse;
import com.crm.entity.AuditLog;
import com.crm.exception.BadRequestException;
import com.crm.repository.AuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.Predicate;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Audit loglarini o'qish, filtrlash, facets va eksport. Yozish {@code com.crm.audit} paketida. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuditLogService {

    private static final int MAX_PAGE_SIZE = 200;
    /** facets: sana berilmasa — oxirgi 30 kun. */
    private static final int DEFAULT_FACET_DAYS = 30;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final AuditProperties properties;

    /**
     * {@code GET /api/audit} filtrlari — hammasi ixtiyoriy, ro'yxatlar ko'p qiymatli (ichida OR, o'zaro AND).
     *
     * @param source  ANNOTATION (eski NULL ham) | HTTP
     * @param success true (eski NULL ham) | false
     * @param q       matn: summary, obyekt nomi, foydalanuvchi, yo'l (registrsiz)
     */
    @Builder
    public record Filter(List<String> modules, List<String> actions, List<Long> userIds, List<String> roles,
                         String source, List<String> httpMethods, Boolean success, Integer statusCode,
                         String entityType, Long entityId, LocalDate from, LocalDate to, String q) {
    }

    @Transactional(readOnly = true)
    public PageResponse<AuditLogResponse> search(Filter filter, int page, int size) {
        int pageSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Pageable pageable = PageRequest.of(
            Math.max(page, 0), pageSize, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id")));

        Page<AuditLog> result = auditLogRepository.findAll(spec(filter), pageable);

        return PageResponse.<AuditLogResponse>builder()
            .content(result.getContent().stream().map(this::toResponse).toList())
            .pageNumber(result.getNumber())
            .pageSize(result.getSize())
            .totalElements(result.getTotalElements())
            .totalPages(result.getTotalPages())
            .last(result.isLast())
            .build();
    }

    /** Eski imzo (oldingi controller / testlar) — bitta qiymatli filtrlar. */
    @Transactional(readOnly = true)
    public PageResponse<AuditLogResponse> search(
            LocalDate from, LocalDate to,
            Long userId, String action, String entityType, Long entityId,
            String q, int page, int size) {
        return search(Filter.builder()
            .from(from).to(to)
            .userIds(userId != null ? List.of(userId) : null)
            .actions(action != null && !action.isBlank() ? List.of(action) : null)
            .entityType(entityType).entityId(entityId).q(q)
            .build(), page, size);
    }

    @Transactional(readOnly = true)
    public List<AuditLogResponse> getEntityHistory(String entityType, Long entityId) {
        return auditLogRepository
            .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(entityType, entityId)
            .stream()
            // Obyekt tarixi — bo'lgan o'zgarishlar; rad etilgan urinishlar (HTTP 4xx/5xx) faqat to'liq jurnalda
            .filter(a -> !Boolean.FALSE.equals(a.getSuccess()))
            .map(this::toResponse)
            .toList();
    }

    /** Dropdown uchun: bazada haqiqatan uchraydigan qiymatlar. */
    @Transactional(readOnly = true)
    public Map<String, Object> getFilterOptions() {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("actions", auditLogRepository.findDistinctActions());
        options.put("entityTypes", auditLogRepository.findDistinctEntityTypes());
        return options;
    }

    // ════════════════════════════════════════════════════════════════════
    // Facets — GET /api/audit/facets?from=&to=
    // ════════════════════════════════════════════════════════════════════

    /** Variant va soni. {@code label} — foydalanuvchi uchun username. */
    public record FacetItem(String value, String label, long count) {
    }

    /**
     * Davrdagi filtr variantlari soni bilan: modullar (eski yozuvlar obyekt turidan), amallar, foydalanuvchilar,
     * rollar, manba, HTTP metodlar, natija. Kamayish tartibida.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> facets(LocalDate from, LocalDate to) {
        LocalDate t = to != null ? to : LocalDate.now();
        LocalDate f = from != null ? from : t.minusDays(DEFAULT_FACET_DAYS);
        if (f.isAfter(t)) {
            throw new BadRequestException("from > to");
        }
        LocalDateTime fromDt = f.atStartOfDay();
        LocalDateTime toDt = t.atTime(LocalTime.MAX);

        Map<String, Long> modules = new TreeMap<>();
        for (Object[] r : auditLogRepository.countByModuleAndEntityType(fromDt, toDt)) {
            String module = AuditModules.effective((String) r[0], (String) r[1]);
            modules.merge(module, ((Number) r[2]).longValue(), Long::sum);
        }
        Map<String, Long> sources = new TreeMap<>();
        for (Object[] r : auditLogRepository.countBySource(fromDt, toDt)) {
            sources.merge(AuditSource.effective((String) r[0]), ((Number) r[1]).longValue(), Long::sum);
        }
        Map<String, Long> results = new LinkedHashMap<>();
        for (Object[] r : auditLogRepository.countBySuccess(fromDt, toDt)) {
            String key = Boolean.FALSE.equals(r[0]) ? "false" : "true";
            results.merge(key, ((Number) r[1]).longValue(), Long::sum);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", f);
        out.put("to", t);
        out.put("modules", sorted(modules));
        out.put("actions", simple(auditLogRepository.countByAction(fromDt, toDt)));
        List<FacetItem> users = new ArrayList<>();
        for (Object[] r : auditLogRepository.countByUser(fromDt, toDt)) {
            Long id = r[0] != null ? ((Number) r[0]).longValue() : null;
            String username = (String) r[1];
            if (id == null && username == null) {
                users.add(new FacetItem(null, "(tizim / anonim)", ((Number) r[2]).longValue()));
            } else {
                users.add(new FacetItem(id != null ? id.toString() : null, username, ((Number) r[2]).longValue()));
            }
        }
        out.put("users", users);
        out.put("roles", simple(auditLogRepository.countByRole(fromDt, toDt)));
        out.put("sources", sorted(sources));
        out.put("httpMethods", simple(auditLogRepository.countByHttpMethod(fromDt, toDt)));
        out.put("success", sorted(results));
        return out;
    }

    private static List<FacetItem> simple(List<Object[]> rows) {
        List<FacetItem> list = new ArrayList<>();
        for (Object[] r : rows) {
            String v = r[0] != null ? r[0].toString() : null;
            list.add(new FacetItem(v, v, ((Number) r[1]).longValue()));
        }
        return list;
    }

    private static List<FacetItem> sorted(Map<String, Long> counts) {
        return counts.entrySet().stream()
            .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
            .map(e -> new FacetItem(e.getKey(), e.getKey(), e.getValue()))
            .toList();
    }

    // ════════════════════════════════════════════════════════════════════
    // Eksport — GET /api/audit/export?format=csv|xlsx
    // ════════════════════════════════════════════════════════════════════

    private static final String[] EXPORT_HEADERS = {
        "ID", "Vaqt", "Foydalanuvchi", "Rol", "Manba", "Modul", "Amal", "Obyekt turi", "Obyekt ID", "Obyekt",
        "Tavsif", "Metod", "Yo'l", "Status", "Natija", "Davomiylik (ms)", "IP", "O'zgarishlar", "So'rov"};

    /** Joriy filtr bo'yicha, yangidan eskiga, ko'pi bilan {@code app.audit.export-max-rows} qator. */
    @Transactional(readOnly = true)
    public byte[] export(Filter filter, String format) {
        int max = Math.max(properties.getExportMaxRows(), 1);
        List<AuditLog> rows = auditLogRepository.findAll(spec(filter),
            PageRequest.of(0, max, Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"))))
            .getContent();
        return "xlsx".equalsIgnoreCase(format) ? xlsx(rows) : csv(rows);
    }

    private static List<Object> exportRow(AuditLog a) {
        List<Object> v = new ArrayList<>();
        v.add(a.getId());
        v.add(a.getCreatedAt() != null ? a.getCreatedAt().format(TS) : null);
        v.add(a.getUsername());
        v.add(a.getUserRole());
        v.add(AuditSource.effective(a.getSource()));
        v.add(AuditModules.effective(a.getModule(), a.getEntityType()));
        v.add(a.getAction());
        v.add(a.getEntityType());
        v.add(a.getEntityId());
        v.add(a.getEntityLabel());
        v.add(a.getSummary());
        v.add(a.getHttpMethod());
        v.add(a.getPath());
        v.add(a.getStatusCode());
        v.add(Boolean.FALSE.equals(a.getSuccess()) ? "XATO" : "OK");
        v.add(a.getDurationMs());
        v.add(a.getIpAddress());
        v.add(a.getDetailsJson());
        v.add(a.getRequestSummary());
        return v;
    }

    private static byte[] csv(List<AuditLog> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('﻿');   // Excel UTF-8 ni tanishi uchun BOM
        appendCsv(sb, List.of((Object[]) EXPORT_HEADERS));
        for (AuditLog a : rows) {
            appendCsv(sb, exportRow(a));
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendCsv(StringBuilder sb, List<?> values) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Object v = values.get(i);
            if (v == null) {
                continue;
            }
            String s = v.toString();
            // CSV injection: formula bilan boshlanadigan matn Excel'da bajarilmasin
            if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 && !(v instanceof Number)) {
                s = "'" + s;
            }
            if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
                s = '"' + s.replace("\"", "\"\"") + '"';
            }
            sb.append(s);
        }
        sb.append("\r\n");
    }

    private static byte[] xlsx(List<AuditLog> rows) {
        SXSSFWorkbook wb = new SXSSFWorkbook(200);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Audit");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            Row header = sheet.createRow(0);
            for (int i = 0; i < EXPORT_HEADERS.length; i++) {
                Cell c = header.createCell(i);
                c.setCellValue(EXPORT_HEADERS[i]);
                c.setCellStyle(bold);
            }
            int r = 1;
            for (AuditLog a : rows) {
                Row row = sheet.createRow(r++);
                List<Object> values = exportRow(a);
                for (int i = 0; i < values.size(); i++) {
                    Object v = values.get(i);
                    if (v == null) {
                        continue;
                    }
                    Cell c = row.createCell(i);
                    if (v instanceof Number n) {
                        c.setCellValue(n.doubleValue());
                    } else {
                        String s = v.toString();
                        // Excel katak chegarasi 32767 belgi
                        c.setCellValue(s.length() > 32000 ? s.substring(0, 32000) : s);
                    }
                }
            }
            sheet.createFreezePane(0, 1);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Audit eksport (xlsx) yozilmadi", e);
        } finally {
            wb.dispose();
            try {
                wb.close();
            } catch (IOException ignored) {
                // vaqtinchalik fayllar dispose() da o'chirildi
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════
    // Filtr
    // ════════════════════════════════════════════════════════════════════

    Specification<AuditLog> spec(Filter f) {
        Filter filter = f != null ? f : Filter.builder().build();
        final LocalDateTime fromDt = filter.from() != null ? filter.from().atStartOfDay() : null;
        final LocalDateTime toDt = filter.to() != null ? filter.to().atTime(LocalTime.MAX) : null;
        final List<String> modules = clean(filter.modules(), true);
        final List<String> actions = clean(filter.actions(), false);
        final List<String> roles = clean(filter.roles(), false);
        final List<String> methods = clean(filter.httpMethods(), false);
        final List<Long> userIds = filter.userIds() != null
            ? filter.userIds().stream().filter(Objects::nonNull).toList() : List.of();
        final String source = blankToNull(filter.source());
        final String entityTypeValue = blankToNull(filter.entityType());
        final String text = blankToNull(filter.q());

        Specification<AuditLog> spec = Specification.where(null);
        if (fromDt != null) {
            spec = spec.and((r, cq, cb) -> cb.greaterThanOrEqualTo(r.get("createdAt"), fromDt));
        }
        if (toDt != null) {
            spec = spec.and((r, cq, cb) -> cb.lessThanOrEqualTo(r.get("createdAt"), toDt));
        }
        if (!userIds.isEmpty()) {
            spec = spec.and((r, cq, cb) -> r.get("userId").in(userIds));
        }
        if (!actions.isEmpty()) {
            List<String> upper = actions.stream().map(a -> a.toUpperCase(Locale.ROOT)).toList();
            spec = spec.and((r, cq, cb) -> r.get("action").in(upper));
        }
        if (!roles.isEmpty()) {
            List<String> upper = roles.stream().map(a -> a.toUpperCase(Locale.ROOT)).toList();
            spec = spec.and((r, cq, cb) -> r.get("userRole").in(upper));
        }
        if (!methods.isEmpty()) {
            List<String> upper = methods.stream().map(a -> a.toUpperCase(Locale.ROOT)).toList();
            spec = spec.and((r, cq, cb) -> r.get("httpMethod").in(upper));
        }
        if (!modules.isEmpty()) {
            // module yo'q (eski / so'rovsiz) yozuvlar — obyekt turi bo'yicha o'z moduliga tushadi
            List<String> types = new ArrayList<>();
            for (String m : modules) {
                types.addAll(AuditModules.entityTypesOf(m));
            }
            spec = spec.and((r, cq, cb) -> {
                Predicate byModule = r.get("module").in(modules);
                if (types.isEmpty()) {
                    return byModule;
                }
                return cb.or(byModule, cb.and(cb.isNull(r.get("module")), r.get("entityType").in(types)));
            });
        }
        if (source != null) {
            String s = source.toUpperCase(Locale.ROOT);
            if (AuditSource.ANNOTATION.equals(s)) {
                spec = spec.and((r, cq, cb) -> cb.or(cb.isNull(r.get("source")),
                    cb.equal(r.get("source"), AuditSource.ANNOTATION)));
            } else {
                spec = spec.and((r, cq, cb) -> cb.equal(r.get("source"), s));
            }
        }
        if (filter.success() != null) {
            if (filter.success()) {
                spec = spec.and((r, cq, cb) -> cb.or(cb.isNull(r.get("success")), cb.isTrue(r.get("success"))));
            } else {
                spec = spec.and((r, cq, cb) -> cb.isFalse(r.get("success")));
            }
        }
        if (filter.statusCode() != null) {
            Integer code = filter.statusCode();
            spec = spec.and((r, cq, cb) -> cb.equal(r.get("statusCode"), code));
        }
        if (entityTypeValue != null) {
            spec = spec.and((r, cq, cb) -> cb.equal(r.get("entityType"), entityTypeValue));
        }
        if (filter.entityId() != null) {
            Long entityId = filter.entityId();
            spec = spec.and((r, cq, cb) -> cb.equal(r.get("entityId"), entityId));
        }
        if (text != null) {
            final String like = "%" + text.toLowerCase(Locale.ROOT) + "%";
            spec = spec.and((r, cq, cb) -> cb.or(
                cb.like(cb.lower(cb.coalesce(r.get("summary"), "")), like),
                cb.like(cb.lower(cb.coalesce(r.get("entityLabel"), "")), like),
                cb.like(cb.lower(cb.coalesce(r.get("username"), "")), like),
                cb.like(cb.lower(cb.coalesce(r.get("path"), "")), like)));
        }
        return spec;
    }

    /** Bo'sh / takroriy qiymatlar olib tashlanadi; "a,b" ko'rinishi ham qabul qilinadi. */
    private static List<String> clean(Collection<String> values, boolean lower) {
        List<String> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (String v : values) {
            if (v == null) {
                continue;
            }
            for (String part : v.split(",")) {
                String p = part.trim();
                if (p.isEmpty()) {
                    continue;
                }
                p = lower ? p.toLowerCase(Locale.ROOT) : p;
                if (!out.contains(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private AuditLogResponse toResponse(AuditLog a) {
        return AuditLogResponse.builder()
            .id(a.getId())
            .createdAt(a.getCreatedAt())
            .userId(a.getUserId())
            .username(a.getUsername())
            .userRole(a.getUserRole())
            .action(a.getAction())
            .entityType(a.getEntityType())
            .entityId(a.getEntityId())
            .entityLabel(a.getEntityLabel())
            .summary(a.getSummary())
            .details(parseJson(a.getDetailsJson()))
            .ipAddress(a.getIpAddress())
            .source(AuditSource.effective(a.getSource()))
            .module(AuditModules.effective(a.getModule(), a.getEntityType()))
            .httpMethod(a.getHttpMethod())
            .path(a.getPath())
            .statusCode(a.getStatusCode())
            .success(!Boolean.FALSE.equals(a.getSuccess()))
            .durationMs(a.getDurationMs())
            .request(parseJson(a.getRequestSummary()))
            .userAgent(a.getUserAgent())
            .build();
    }

    /** Frontend qayta parse qilmasin — JSON obyekt sifatida qaytadi. */
    private Object parseJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            log.warn("Audit JSON parse qilinmadi (xom matn qaytariladi): {}", e.getClass().getSimpleName());
            return json;
        }
    }

    private static String blankToNull(String v) {
        return (v == null || v.isBlank()) ? null : v.trim();
    }
}
