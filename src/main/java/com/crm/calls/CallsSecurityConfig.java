package com.crm.calls;

import com.crm.audit.HttpAuditFilter;
import com.crm.config.Messages;
import com.crm.exception.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.web.cors.CorsConfigurationSource;

import java.io.IOException;
import java.time.LocalDateTime;

/**
 * "Adizone Qo'ng'iroqlar" ilova zanjiri (docs/design/calls.md §3): {@code /api/calls/app/**} faqat shu zanjirda,
 * {@code @Order(2)} — Mini App zanjiridan ({@code @Order(1)}) keyin, admin zanjiridan oldin. Zanjir faqat qurilma
 * tokenini ({@code X-Device-Token}) biladi: admin JWT bu yerda 401, qurilma tokeni admin zanjirida 401.
 *
 * <ul>
 *   <li>{@code /api/calls/app/**} — {@link CallDeviceFilter#ROLE}, {@link #VERSION_PATH} bundan MUSTASNO;</li>
 *   <li>ochiq (alohida zanjir, {@link #callsPublicSecurityFilterChain}): {@link #VERSION_PATH} — ilova uni ataylab
 *       tokensiz so'raydi (kirilmagan qurilma, majburiy yangilash oynasi), token kelsa faqat qo'shimcha maydonlar
 *       uchun o'qiladi, yaroqsiz bo'lsa ham 401 EMAS; {@link CallReleaseService#DOWNLOAD_PATH} — APK.</li>
 * </ul>
 * Qurilmani ro'yxatdan o'tkazish ({@code POST /api/calls/devices/register}) — admin zanjirida, oddiy JWT bilan.
 */
@Configuration
public class CallsSecurityConfig {

    public static final String PATH = "/api/calls/app/**";
    public static final String VERSION_PATH = "/api/calls/app/version";

    @Bean
    @Order(2)
    public SecurityFilterChain callsAppSecurityFilterChain(HttpSecurity http,
                                                           CallDeviceService deviceService,
                                                           CallsProperties properties,
                                                           ObjectMapper objectMapper,
                                                           Messages messages,
                                                           HttpAuditFilter httpAuditFilter) throws Exception {
        ErrorWriter errors = new ErrorWriter(objectMapper, messages);
        http
            // /version — ochiq zanjirda (ikki zanjir bir-biriga tegmaydi, @Order tartibiga bog'liq emas)
            .securityMatcher(new AndRequestMatcher(new AntPathRequestMatcher(PATH),
                new NegatedRequestMatcher(new AntPathRequestMatcher(VERSION_PATH))))
            .csrf(AbstractHttpConfigurer::disable)
            // Mobil ilova — brauzer emas, CORS kerak emas
            .cors(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(auth -> auth
                .anyRequest().hasAuthority(CallDeviceFilter.ROLE))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((req, res, e) -> {
                    Object reason = req.getAttribute(CallDeviceFilter.REASON_ATTR);
                    errors.write(res, HttpStatus.UNAUTHORIZED.value(), HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                        reason != null ? reason.toString() : "calls.device.unauthorized");
                })
                .accessDeniedHandler((req, res, e) ->
                    errors.write(res, HttpStatus.FORBIDDEN.value(), HttpStatus.FORBIDDEN.getReasonPhrase(),
                        "calls.forbidden")))
            .addFilterBefore(new CallDeviceFilter(deviceService, properties, errors),
                UsernamePasswordAuthenticationFilter.class)
            // Umumiy HTTP audit (V99): sinxron / heartbeat / ack / yozuv yuklash — istisno (AuditProperties)
            .addFilterAfter(httpAuditFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /**
     * Ochiq yo'llar (docs/design/calls.md §4.9, §7.5) — faqat shu ikkitasi: {@link #VERSION_PATH} va
     * {@link CallReleaseService#DOWNLOAD_PATH}. {@code /api/calls/app/**} ning qolgani qurilma zanjirida,
     * {@code /api/calls/**} ning qolgani admin zanjirida (JWT). Admin zanjiridan oldin turishi shart.
     *
     * <p>CORS — admin zanjiri bilan AYNAN o'sha {@code corsConfigurationSource} ({@code SecurityConfig},
     * {@code ALLOWED_ORIGIN_PATTERNS}): admin panel ({@code admin.adizone.uz}) brauzerdan {@code /version} ni so'raydi.
     * Ruxsat etilgan origin'dan preflight ({@code OPTIONS}) — 200 va {@code Access-Control-Allow-Origin}; boshqa
     * origin'ga sarlavha qo'yilmaydi. Qurilma zanjiri (mobil ilova) CORS siz qoladi.
     */
    @Bean
    @Order(value = 2)
    public SecurityFilterChain callsPublicSecurityFilterChain(HttpSecurity http,
                                                             CorsConfigurationSource corsConfigurationSource)
            throws Exception {
        http
            .securityMatcher(VERSION_PATH, CallReleaseService.DOWNLOAD_PATH)
            .csrf(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .requestCache(AbstractHttpConfigurer::disable);
        return http.build();
    }

    /** {@code GlobalExceptionHandler.handleCoded} bilan bir xil shakl. */
    @RequiredArgsConstructor
    public static class ErrorWriter {

        private final ObjectMapper objectMapper;
        private final Messages messages;

        public void write(HttpServletResponse response, int status, String error, String code) throws IOException {
            response.setStatus(status);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            objectMapper.writeValue(response.getOutputStream(), ErrorResponse.builder()
                .timestamp(LocalDateTime.now())
                .status(status)
                .error(error)
                .message(messages.get(code))
                .code(code)
                .build());
        }
    }
}
