package com.crm.service;

import com.crm.entity.Lead;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.exception.ForbiddenException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.LeadRepository;
import com.crm.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Lidlar va vazifalar uchun ko'rish doirasini aniqlaydi —
 * {@link TeacherAccessService} naqshi bo'yicha.
 *
 * <p>Qoida ikkita:
 * <ul>
 *   <li>ADMIN, SUPER_ADMIN, SALES_HEAD — hamma lidlar va vazifalar, cheklovsiz; lidni istalgan
 *       operatorga (qayta) tayinlaydi;</li>
 *   <li>SALES_MANAGER — faqat {@code assignedUser} o'zi bo'lgan lidlar ({@code app.leads.sales-see-unassigned=true}
 *       bo'lsa biriktirilmaganlari ham);</li>
 *   <li>TARGETOLOG (V103) — barcha sotuv ({@code counts_in_sales}) voronkalari lidlari, mas'ulidan qat'i nazar; faqat
 *       o'qish. Lid / vazifa mas'uli bo'la olmaydi ({@link #canBeOperator}).</li>
 * </ul>
 *
 * <p>Doira {@link LeadScope} sifatida qaytadi ({@link #currentScope()}): ro'yxat so'rovlari uning
 * {@link LeadScope#toSpec()} ini qo'shadi, bitta lidga murojaat {@link #assertCanAccessLead(Lead)} dan o'tadi.
 * Ko'rinmaydigan lid — <b>404</b> (403 emas): sotuvchi begona lid borligini ham bilmasligi kerak.
 *
 * <p>Boshqa rol shu servisga yetib kelsa — 403. Bu "ochiq qolib ketish"
 * xavfini yopadi: {@code SecurityConfig} da yangi rol qo'shilsa ham u
 * jimgina hamma lidni ko'ra olmaydi, balki xato oladi.
 */
@Service
@RequiredArgsConstructor
public class LeadAccessService {

    /** Vazifa mas'uli yoki lid operatori bo'la oladigan rollar. */
    private static final Set<UserRole> OPERATOR_ROLES =
        EnumSet.of(UserRole.SUPER_ADMIN, UserRole.ADMIN, UserRole.SALES_HEAD, UserRole.SALES_MANAGER);

    /** Hamma lid va vazifa: ma'muriyat va sotuv bo'limi rahbari (SALES_HEAD). */
    private static final Set<UserRole> FULL_ACCESS_ROLES =
        EnumSet.of(UserRole.SUPER_ADMIN, UserRole.ADMIN, UserRole.SALES_HEAD);

    private final UserRepository userRepository;
    private final LeadRepository leadRepository;
    private final LeadStageService leadStageService;

    /** true — SALES_MANAGER biriktirilmagan lidlarni ham ko'radi (ro'yxat, kanban, karta). Standart: false. */
    @Value(value = "${app.leads.sales-see-unassigned:false}")
    private boolean salesSeeUnassigned;

    public User getCurrentUserOrThrow() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
            throw new ForbiddenException("Avtorizatsiya talab qilinadi");
        }
        return userRepository.findByUsername(auth.getName())
            .orElseThrow(() -> new ForbiddenException("Foydalanuvchi topilmadi"));
    }

    /** Autentifikatsiya bo'lmasa null — public endpointlar uchun. */
    public User currentUserOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
            return null;
        }
        return userRepository.findByUsername(auth.getName()).orElse(null);
    }

    public boolean hasFullAccess() {
        User user = currentUserOrNull();
        return user != null && FULL_ACCESS_ROLES.contains(user.getRole());
    }

    /**
     * Boshqa xodimning vazifasi yoki lid izohini o'chirish — faqat ma'muriyat (SUPER_ADMIN, ADMIN).
     * SALES_HEAD hammasini ko'radi va qayta tayinlaydi, lekin begona yozuvni o'chirmaydi.
     */
    public boolean canDeleteOthers() {
        User user = currentUserOrNull();
        return user != null && (user.getRole() == UserRole.SUPER_ADMIN || user.getRole() == UserRole.ADMIN);
    }

    public static boolean canBeOperator(UserRole role) {
        return role != null && OPERATOR_ROLES.contains(role);
    }

    public static Set<UserRole> operatorRoles() {
        return OPERATOR_ROLES;
    }

    /**
     * Joriy foydalanuvchining lid doirasi — YAGONA qoida. Lidlarga ruxsati yo'q rol — 403.
     */
    public LeadScope currentScope() {
        User user = getCurrentUserOrThrow();
        // V101: rolga ko'rinmaydigan voronkalar (lead_pipelines.visible_roles) — har ikki doirada ham chiqariladi
        if (FULL_ACCESS_ROLES.contains(user.getRole())) {
            return LeadScope.all().hiding(leadStageService.hiddenCodesFor(user.getRole()));
        }
        if (user.getRole() == UserRole.SALES_MANAGER) {
            return LeadScope.own(user.getId(), salesSeeUnassigned)
                .hiding(leadStageService.hiddenCodesFor(user.getRole()));
        }
        // V103: TARGETOLOG — barcha sotuv lidlari (mas'ulidan qat'i nazar), faqat counts_in_sales voronkalar
        // (PipelineView.visibleTo). Faqat o'qish — yozuv yo'llari SecurityConfig/TargetologAccess da yopiq.
        if (user.getRole() == UserRole.TARGETOLOG) {
            return LeadScope.all().hiding(leadStageService.hiddenCodesFor(user.getRole()));
        }
        throw new ForbiddenException("Lidlarga ruxsat yo'q");
    }

    /**
     * Voronka joriy foydalanuvchiga ko'rinadimi (V101). Ko'rinmasa — 404 {@code leadPipeline.notFound} (begona lid
     * kabi: borligi ham bilinmasin). Lidlarga ruxsati yo'q rol — 403.
     */
    public LeadStageService.PipelineView requireVisiblePipeline(Long pipelineId) {
        User user = getCurrentUserOrThrow();
        LeadStageService.PipelineView p = leadStageService.requirePipeline(pipelineId);
        if (!p.visibleTo(user.getRole())) {
            throw com.crm.exception.CodedException.notFound("leadPipeline.notFound", pipelineId);
        }
        return p;
    }

    /** Bosqich (lid ko'chiriladigan manzil) joriy foydalanuvchiga ko'rinadigan voronkadami; aks holda 403. */
    public void assertCanUseStage(String statusCode) {
        if (!currentScope().permitsStatus(statusCode)) {
            throw com.crm.exception.CodedException.forbidden("lead.pipeline.forbidden", statusCode);
        }
    }

    /** Ro'yxat so'rovlari uchun: joriy doiradagi lidlar. */
    public Specification<Lead> visibleLeads() {
        return currentScope().toSpec();
    }

    /**
     * Cheklov doirasi: to'liq huquqda {@code empty}, SALES_MANAGER uchun o'zining {@code userId} si.
     * Endi faqat "cheklanganmi + kim" savoli uchun (yangi lid / vazifa mas'ulini aniqlash, vazifalar ro'yxati);
     * lidlarni filtrlash — {@link #currentScope()}.
     */
    public Optional<Long> resolveOperatorScope() {
        return Optional.ofNullable(currentScope().userId());
    }

    /** Lid yo'q yoki doiradan tashqarida — 404. */
    public Lead requireVisibleLead(Long leadId) {
        Lead lead = leadRepository.findById(leadId)
            .orElseThrow(() -> new ResourceNotFoundException("Lead", leadId));
        assertCanAccessLead(lead);
        return lead;
    }

    /**
     * Istisnosiz tekshiruv: lid bor va joriy doirada. Lidlarga ruxsati yo'q rol (403 o'rniga) — false.
     */
    public boolean canSeeLead(Long leadId) {
        try {
            LeadScope scope = currentScope();
            return leadRepository.findById(leadId).map(scope::permits).orElse(false);
        } catch (ForbiddenException e) {
            return false;
        }
    }

    public void assertCanAccessLead(Long leadId) {
        requireVisibleLead(leadId);
    }

    public void assertCanAccessLead(Lead lead) {
        if (!currentScope().permits(lead)) {
            throw new ResourceNotFoundException("Lead", lead.getId());
        }
    }
}
