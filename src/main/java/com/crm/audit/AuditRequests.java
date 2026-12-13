package com.crm.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** So'rovdan audit uchun umumiy qiymatlar: mijoz IP si, qisqa User-Agent, joriy foydalanuvchi. */
public final class AuditRequests {

    static final int IP_MAX = 45;
    static final int USER_AGENT_MAX = 200;
    private static final String ROLE_PREFIX = "ROLE_";

    private AuditRequests() {
    }

    /** Joriy foydalanuvchi (SecurityContext) — anonim bo'lsa null. */
    public record Actor(String username, String role) {
    }

    static Actor currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth instanceof AnonymousAuthenticationToken || !auth.isAuthenticated()
                || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
            return null;
        }
        String role = auth.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(a -> a != null && a.startsWith(ROLE_PREFIX))
            .map(a -> a.substring(ROLE_PREFIX.length()))
            .findFirst()
            .orElse(null);
        return new Actor(trim(auth.getName(), 100), trim(role, 30));
    }

    static HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }

    static String userAgent(HttpServletRequest request) {
        return request != null ? trim(request.getHeader("User-Agent"), USER_AGENT_MAX) : null;
    }

    /**
     * Haqiqiy mijoz IP si. Ilova nginx ortida ishlaydi, shuning uchun
     * {@code getRemoteAddr()} har doim proxy manzilini (127.0.0.1) qaytaradi.
     *
     * <p>Tartib: X-Forwarded-For dagi BIRINCHI manzil (zanjirdagi eng chekka
     * mijoz) -> X-Real-IP -> getRemoteAddr().
     */
    static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = firstForwardedFor(request.getHeader("X-Forwarded-For"));
        if (forwarded != null) {
            return trim(normalizeIp(forwarded), IP_MAX);
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return trim(normalizeIp(realIp.trim()), IP_MAX);
        }
        return trim(normalizeIp(request.getRemoteAddr()), IP_MAX);
    }

    /** "203.0.113.9, 10.0.0.1, 127.0.0.1" -> "203.0.113.9" */
    private static String firstForwardedFor(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        int comma = header.indexOf(',');
        String first = (comma > 0 ? header.substring(0, comma) : header).trim();
        return first.isEmpty() ? null : first;
    }

    /** IPv6 localhost o'qishga noqulay — IPv4 shakliga keltiriladi. */
    private static String normalizeIp(String ip) {
        if (ip == null) {
            return null;
        }
        String v = ip.trim();
        if ("::1".equals(v) || "0:0:0:0:0:0:0:1".equals(v)) {
            return "127.0.0.1";
        }
        return v;
    }

    static String trim(String v, int max) {
        if (v == null) {
            return null;
        }
        return v.length() <= max ? v : v.substring(0, max);
    }
}
