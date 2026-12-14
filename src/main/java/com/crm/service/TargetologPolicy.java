package com.crm.service;

import com.crm.security.TargetologAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * TARGETOLOG (V103) javoblaridagi maydon qoidalari — sozlamadan:
 * <ul>
 *   <li>{@code app.roles.targetolog.show-phone} (standart {@code true}) — false bo'lsa lid telefoni (va ota-ona
 *       telefoni) javobda {@code null};</li>
 *   <li>{@code app.roles.targetolog.show-revenue} (standart {@code false}) — false bo'lsa analitikadagi tushum
 *       ({@code revenue}) maydonlari {@code null}.</li>
 * </ul>
 * Boshqa rollarga ta'sir yo'q. Rol joriy so'rovning SecurityContext idan aniqlanadi (bazaga so'rov yo'q).
 */
@Component
public class TargetologPolicy {

    @Value(value = "${app.roles.targetolog.show-phone:true}")
    private boolean showPhone;

    @Value(value = "${app.roles.targetolog.show-revenue:false}")
    private boolean showRevenue;

    public boolean isCurrent() {
        return TargetologAccess.isCurrentUser();
    }

    /** Joriy so'rovda lid telefoni yashirilsinmi. */
    public boolean hidePhone() {
        return !showPhone && isCurrent();
    }

    /** Joriy so'rovda analitika tushumi yashirilsinmi. */
    public boolean hideRevenue() {
        return !showRevenue && isCurrent();
    }

    public String phone(String value) {
        return hidePhone() ? null : value;
    }

    public BigDecimal revenue(BigDecimal value) {
        return hideRevenue() ? null : value;
    }
}
