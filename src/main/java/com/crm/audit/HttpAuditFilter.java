package com.crm.audit;

import com.crm.entity.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Umumiy HTTP audit qatlami: har bir o'zgartiruvchi {@code /api/**} so'rov (POST/PUT/PATCH/DELETE) va
 * eksport / yuklab olish GET'lari ({@link AuditProperties#getExportPaths()}) uchun audit yozuvi.
 *
 * <ul>
 *   <li><b>Dublikat yo'q.</b> So'rov ichida {@code @Audited} yozuv(lar) tayyorlangan bo'lsa ({@link HttpAuditScope}),
 *       HTTP maydonlari o'sha yozuv(lar)ga qo'shiladi va alohida HTTP yozuvi yaratilmaydi.</li>
 *   <li><b>Muvaffaqiyatsiz so'rovlar</b> (4xx/5xx) ham — {@code success = false}, xato kodi summary'da; 401 —
 *       yozilmaydi (token muddati o'tgan / anonim skanerlar).</li>
 *   <li><b>Istisnolar</b> — {@link AuditProperties#getExcludePaths()}.</li>
 *   <li><b>So'rovni hech qachon buzmaydi:</b> saqlash asinxron, alohida tranzaksiyada ({@link AuditRecorder});
 *       tayyorlashdagi har qanday xato yutiladi va faqat log qilinadi (sirsiz: metod, yo'l, xato turi).</li>
 * </ul>
 *
 * <p>Xavfsizlik zanjirlari ichida, autentifikatsiya filtridan KEYIN turadi ({@code SecurityConfig},
 * {@code AppSecurityConfig}, {@code CallsSecurityConfig}) — foydalanuvchi ma'lum, URL qoidasi rad etgan 403 ham
 * ko'rinadi. Servlet darajasida avtomatik ro'yxatdan o'tmaydi ({@link AuditWebConfig}).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class HttpAuditFilter extends OncePerRequestFilter {

    /** {@link AuditErrorCaptureAdvice} yozadi: xato javobining kodi va xabari. */
    public static final String ERROR_ATTRIBUTE = HttpAuditFilter.class.getName() + ".ERROR";

    public record CapturedError(String code, String message) {
    }

    private static final int SUMMARY_MAX = 500;
    private static final int LABEL_MAX = 255;

    private final AuditProperties properties;
    private final AuditRecorder auditRecorder;
    private final ObjectMapper objectMapper;

    private final AntPathMatcher matcher = new AntPathMatcher();

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.isEnabled() || !properties.isHttpEnabled()) {
            return true;
        }
        String path = pathOf(request);
        if (!path.startsWith("/api/")) {
            return true;
        }
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        if (isExcluded(method, path)) {
            return true;
        }
        return switch (method) {
            case "POST", "PUT", "PATCH", "DELETE" -> false;
            case "GET" -> !isExport(path);
            default -> true;
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        HttpServletRequest wrapped = request;
        if (!isMultipart(request) && !"GET".equalsIgnoreCase(request.getMethod())) {
            wrapped = new ContentCachingRequestWrapper(request, Math.max(properties.getBodyCacheBytes(), 0));
        }
        HttpAuditScope scope = HttpAuditScope.open();
        Throwable failure = null;
        try {
            chain.doFilter(wrapped, response);
        } catch (IOException | ServletException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            try {
                complete(wrapped, response, scope, failure, started);
            } catch (Throwable t) {
                // Sirsiz: so'rov tanasi va sarlavhalar logga tushmaydi
                log.warn("HTTP audit yozuvi tayyorlanmadi: {} {} ({})",
                    request.getMethod(), pathOf(request), t.getClass().getSimpleName());
            } finally {
                HttpAuditScope.close();
            }
        }
    }

    private void complete(HttpServletRequest request, HttpServletResponse response, HttpAuditScope scope,
                          Throwable failure, long started) {
        int status = response.getStatus();
        if (failure != null && status < HttpStatus.BAD_REQUEST.value()) {
            status = HttpStatus.INTERNAL_SERVER_ERROR.value();
        }
        boolean success = status < HttpStatus.BAD_REQUEST.value();
        long durationMs = (System.nanoTime() - started) / 1_000_000L;

        String method = request.getMethod().toUpperCase(Locale.ROOT);
        String uri = pathOf(request);
        boolean export = "GET".equals(method);
        HttpAuditClassifier.Classification c = HttpAuditClassifier.classify(
            method, patternOf(request), uri, uriVarsOf(request), export);
        String summary = requestSummary(request, status, success, failure);

        List<AuditLog> drafts = scope.drafts();
        if (!drafts.isEmpty()) {
            // @Audited yozuv(lar)i bor — HTTP maydonlari o'shalarga, alohida HTTP yozuvi yo'q
            for (AuditLog d : drafts) {
                d.setModule(c.module());
                d.setHttpMethod(method);
                d.setPath(c.path());
                d.setStatusCode(status);
                d.setSuccess(success);
                d.setDurationMs(durationMs);
                d.setRequestSummary(summary);
                if (d.getIpAddress() == null) {
                    d.setIpAddress(AuditRequests.clientIp(request));
                }
                if (d.getUserAgent() == null) {
                    d.setUserAgent(AuditRequests.userAgent(request));
                }
                auditRecorder.record(d);
            }
            return;
        }
        if (status == HttpStatus.UNAUTHORIZED.value()) {
            return;
        }
        if (success && scope.recordedDirectly()) {
            // Amal o'z yozuvini shu tranzaksiyada saqlagan (LEAD_DELETED) — ikkinchi yozuv kerak emas
            return;
        }

        AuditRequests.Actor actor = AuditRequests.currentActor();
        AuditLog row = AuditLog.builder()
            .createdAt(LocalDateTime.now())
            .username(actor != null ? actor.username() : null)
            .userRole(actor != null ? actor.role() : null)
            .action(c.action())
            .entityType(trim(c.entityType(), 50))
            .entityId(c.entityId())
            .entityLabel(trim(label(c), LABEL_MAX))
            .summary(trim(method + " " + c.path() + " — " + status, SUMMARY_MAX))
            .ipAddress(AuditRequests.clientIp(request))
            .userAgent(AuditRequests.userAgent(request))
            .source(AuditSource.HTTP)
            .module(c.module())
            .httpMethod(method)
            .path(c.path())
            .statusCode(status)
            .success(success)
            .durationMs(durationMs)
            .requestSummary(summary)
            .build();
        auditRecorder.record(row);
    }

    private static String label(HttpAuditClassifier.Classification c) {
        if (c.entityType() == null) {
            return null;
        }
        return c.entityId() != null ? c.entityType() + " #" + c.entityId() : c.entityType();
    }

    private String requestSummary(HttpServletRequest request, int status, boolean success, Throwable failure) {
        try {
            byte[] body = null;
            boolean truncated = false;
            ContentCachingRequestWrapper cache =
                WebUtils.getNativeRequest(request, ContentCachingRequestWrapper.class);
            if (cache != null) {
                body = cache.getContentAsByteArray();
                long declared = request.getContentLengthLong();
                truncated = declared > 0 && body.length < declared && body.length >= properties.getBodyCacheBytes();
            }
            RequestSummaries.ErrorInfo error = null;
            if (!success) {
                Object captured = request.getAttribute(ERROR_ATTRIBUTE);
                String code = null;
                String message = null;
                if (captured instanceof CapturedError ce) {
                    code = ce.code();
                    message = ce.message();
                } else if (failure != null) {
                    code = failure.getClass().getSimpleName();
                }
                error = new RequestSummaries.ErrorInfo(status, code, message);
            }
            return RequestSummaries.build(objectMapper, params(request), body, truncated, request.getContentType(),
                files(request), error, properties.getSummaryMaxBytes());
        } catch (RuntimeException e) {
            log.debug("Audit request_summary tuzilmadi: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private static Map<String, String[]> params(HttpServletRequest request) {
        Map<String, String[]> map = request.getParameterMap();
        return map == null || map.isEmpty() ? null : new LinkedHashMap<>(map);
    }

    /**
     * Fayl — faqat maydon, nom va hajm; mazmuni o'qilmaydi. Handler'ga yetmagan so'rovda (403 / 404) multipart
     * tahlil qilinmagan — audit uchun yuklamani o'qib chiqmaslik uchun fayllar ko'rsatilmaydi.
     */
    private static List<RequestSummaries.FilePart> files(HttpServletRequest request) {
        if (!isMultipart(request) || patternOf(request) == null) {
            return null;
        }
        List<RequestSummaries.FilePart> list = new ArrayList<>();
        MultipartHttpServletRequest multipart =
            WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
        if (multipart != null) {
            multipart.getMultiFileMap().forEach((field, files) -> {
                for (MultipartFile f : files) {
                    list.add(new RequestSummaries.FilePart(field, f.getOriginalFilename(), f.getSize()));
                }
            });
            return list;
        }
        try {
            Collection<Part> parts = request.getParts();
            for (Part p : parts) {
                if (p.getSubmittedFileName() != null) {
                    list.add(new RequestSummaries.FilePart(p.getName(), p.getSubmittedFileName(), p.getSize()));
                }
            }
        } catch (Exception e) {
            // Multipart tahlil qilinmagan (masalan hajm chegarasi) — fayllarsiz
        }
        return list;
    }

    private static boolean isMultipart(HttpServletRequest request) {
        String ct = request.getContentType();
        return ct != null && ct.toLowerCase(Locale.ROOT).startsWith("multipart/");
    }

    @SuppressWarnings(value = "unchecked")
    private static Map<String, String> uriVarsOf(HttpServletRequest request) {
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return vars instanceof Map<?, ?> m ? (Map<String, String>) m : null;
    }

    private static String patternOf(HttpServletRequest request) {
        Object p = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (p == null) {
            return null;
        }
        String s = p.toString();
        // Catch-all ("/**") handler topilmaganini bildiradi (statik resurs) — haqiqiy yo'ldan
        return s.equals("/**") || s.isBlank() ? null : s;
    }

    private static String pathOf(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String ctx = request.getContextPath();
        if (uri == null) {
            return "";
        }
        return ctx != null && !ctx.isEmpty() && uri.startsWith(ctx) ? uri.substring(ctx.length()) : uri;
    }

    boolean isExcluded(String method, String path) {
        for (String entry : properties.getExcludePaths()) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String pattern = entry.trim();
            int space = pattern.indexOf(' ');
            if (space > 0) {
                String m = pattern.substring(0, space).trim();
                if (!m.equalsIgnoreCase(method)) {
                    continue;
                }
                pattern = pattern.substring(space + 1).trim();
            }
            if (matcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    boolean isExport(String path) {
        for (String pattern : properties.getExportPaths()) {
            if (pattern != null && matcher.match(pattern.trim(), path)) {
                return true;
            }
        }
        return false;
    }

    private static String trim(String v, int max) {
        return AuditRequests.trim(v, max);
    }
}
