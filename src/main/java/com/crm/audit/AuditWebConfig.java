package com.crm.audit;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@link HttpAuditFilter} — {@code @Component}, lekin servlet darajasida ro'yxatdan O'TMAYDI: u faqat xavfsizlik
 * zanjirlari ichida (autentifikatsiyadan keyin) ishlaydi. Aks holda Spring Boot uni zanjirdan keyin ikkinchi marta
 * qo'shardi (OncePerRequestFilter baribir o'tkazib yuboradi, lekin tartib noaniq bo'lardi).
 */
@Configuration
public class AuditWebConfig {

    @Bean
    public FilterRegistrationBean<HttpAuditFilter> httpAuditFilterRegistration(HttpAuditFilter filter) {
        FilterRegistrationBean<HttpAuditFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
