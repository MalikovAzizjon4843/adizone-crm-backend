package com.crm.security;

import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * TARGETOLOG (V103) — faqat o'qish roli: reklama mutaxassisi sotuv lidlarini, voronka/bosqichlarni, rad etish
 * sabablarini, Meta reklama va UTM atributsiyasini va lid analitikasini ko'radi, hech narsani o'zgartirmaydi.
 *
 * <p><b>Rad etish — standart.</b> {@code SecurityConfig} da TARGETOLOG nomidan kelgan HAR QANDAY so'rov
 * ({@link #REQUESTS}) bitta qoidaga tushadi: {@link #ALLOWED} ro'yxatida bo'lsa ruxsat, aks holda 403. Boshqa rollar
 * qoidalariga tegilmaydi. Yangi endpoint qo'shilsa, u TARGETOLOG ga avtomatik YOPIQ bo'ladi. Rol
 * {@code SecurityConfig.STAFF_ROLES} da ataylab yo'q — chat (WebSocket), qidiruv va boshqa "har qanday xodim"
 * yo'llari ham shu sababli yopiq.
 *
 * <p>Ochiq yo'llar (hammasi GET, o'z hisobidan tashqari):
 * <ul>
 *   <li>lidlar: ro'yxat, karta, izohlar, eslatmalar, vazifalar, lenta, bosqich tarixi, kanban-stats, reklama va UTM
 *       filtr variantlari, operatorlar ro'yxati (filtr uchun), rad etish sabablari;</li>
 *   <li>voronkalar, bosqichlar, UTM havolalar (ro'yxat va bitta);</li>
 *   <li>analitika: umumiy ko'rinish, manbalar, leads-by-ad, leads-by-utm;</li>
 *   <li>xizmat yo'llari: {@code /api/auth/me}, {@code /api/enums/**}, o'z bildirishnomalari (o'qish),
 *       o'z profili / parol / onboarding, {@code /error}.</li>
 * </ul>
 * Eksport ({@code /api/leads/export}), {@code /api/leads/stats} (voronka doirasisiz agregat), qo'ng'iroqlar
 * ({@code /api/calls/**}, yozuvlar), o'quvchilar, to'lovlar, kassa, oylik, sozlamalar, audit, chat, qidiruv — ro'yxatda
 * yo'q, ya'ni 403. Controllerlarning {@code @PreAuthorize} lari ham shu ro'yxat bilan bir xil (ikki qavatli himoya).
 */
public final class TargetologAccess {

    public static final String ROLE = "TARGETOLOG";
    private static final String AUTHORITY = "ROLE_" + ROLE;
    private static final String ID = "{id:\\d+}";

    private TargetologAccess() {
    }

    public static boolean isTargetolog(Authentication auth) {
        if (auth == null || auth.getAuthorities() == null) {
            return false;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (AUTHORITY.equals(a.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    /** Joriy so'rov TARGETOLOG nomidanmi (SecurityContext dan). */
    public static boolean isCurrentUser() {
        return isTargetolog(SecurityContextHolder.getContext().getAuthentication());
    }

    /**
     * TARGETOLOG nomidan kelgan so'rov. {@code AuthorizationFilter} JWT filtridan keyin ishlaydi — kontekst shu
     * paytda to'ldirilgan; boshqa rol yoki anonim so'rov bu qoidaga tushmaydi va keyingi qoidalarga o'tadi.
     */
    public static final RequestMatcher REQUESTS = request -> isCurrentUser();

    /** TARGETOLOG ga ochiq yo'llar. Ro'yxatda yo'q — 403. */
    public static final RequestMatcher ALLOWED = new OrRequestMatcher(allowed());

    /** {@link #REQUESTS} qoidasi: ruxsat faqat {@link #ALLOWED} ro'yxatida. */
    public static AuthorizationManager<RequestAuthorizationContext> authorization() {
        return (authentication, context) -> new AuthorizationDecision(ALLOWED.matches(context.getRequest()));
    }

    private static List<RequestMatcher> allowed() {
        List<RequestMatcher> m = new ArrayList<>();
        // ── lidlar (o'qish) ──
        get(m, "/api/leads", "/api/leads/" + ID,
            "/api/leads/" + ID + "/comments", "/api/leads/" + ID + "/notes", "/api/leads/" + ID + "/tasks",
            "/api/leads/" + ID + "/timeline", "/api/leads/" + ID + "/history",
            "/api/leads/kanban-stats", "/api/leads/ad-options", "/api/leads/utm-options", "/api/leads/operators",
            "/api/leads/reject-reasons");
        // ── voronkalar, bosqichlar, UTM havolalar ──
        get(m, "/api/lead-pipelines", "/api/lead-stages", "/api/utm-links", "/api/utm-links/" + ID);
        // ── analitika ──
        get(m, "/api/analytics/overview", "/api/analytics/sources", "/api/analytics/leads-by-ad",
            "/api/analytics/leads-by-utm");
        // ── xizmat yo'llari ──
        get(m, "/api/auth/me", "/api/enums/**", "/api/notifications/me", "/api/notifications/me/unread-count");
        // ── o'z hisobi (profil, avatar, parol, onboarding) — har qanday xodimdagi kabi, faqat o'zi ──
        any(m, "/api/users/me", "/api/users/me/avatar", "/api/users/me/password", "/api/users/me/onboarding",
            "/api/users/me/onboarding/**", "/api/auth/change-password", "/error");
        return m;
    }

    private static void get(List<RequestMatcher> out, String... patterns) {
        for (String p : patterns) {
            out.add(new AntPathRequestMatcher(p, HttpMethod.GET.name()));
        }
    }

    private static void any(List<RequestMatcher> out, String... patterns) {
        for (String p : patterns) {
            out.add(new AntPathRequestMatcher(p));
        }
    }
}
