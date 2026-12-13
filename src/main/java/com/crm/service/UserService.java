package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.Audited;
import com.crm.config.Messages;
import com.crm.dto.request.CreateUserRequest;
import com.crm.dto.request.UpdateUserRequest;
import com.crm.dto.response.PageResponse;
import com.crm.dto.response.PasswordResetResponse;
import com.crm.dto.response.UserResponse;
import com.crm.dto.response.UsernamePreviewResponse;
import com.crm.entity.Teacher;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import com.crm.exception.ConflictException;
import com.crm.exception.ForbiddenException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.RefreshTokenRepository;
import com.crm.repository.TeacherRepository;
import com.crm.repository.UserRepository;
import com.crm.security.PasswordPolicy;
import com.crm.util.SearchSpecs;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {

    /** Chalkash belgilarsiz alifbo: 0/O va 1/l/I ishlatilmaydi. */
    private static final String PASSWORD_ALPHABET =
        "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final int TEMP_PASSWORD_LENGTH = 10;
    private static final int MAX_USERNAME_ATTEMPTS = 1000;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Kirill -> lotin. Ъ va Ь bo'sh qatorga o'tadi (tushib qoladi). */
    private static final Map<Character, String> CYRILLIC = buildCyrillicMap();

    private static Map<Character, String> buildCyrillicMap() {
        Map<Character, String> m = new HashMap<>();
        String[][] pairs = {
            {"А", "A"}, {"Б", "B"}, {"В", "V"}, {"Г", "G"}, {"Д", "D"}, {"Е", "E"},
            {"Ё", "Yo"}, {"Ж", "J"}, {"З", "Z"}, {"И", "I"}, {"Й", "Y"}, {"К", "K"},
            {"Л", "L"}, {"М", "M"}, {"Н", "N"}, {"О", "O"}, {"П", "P"}, {"Р", "R"},
            {"С", "S"}, {"Т", "T"}, {"У", "U"}, {"Ф", "F"}, {"Х", "X"}, {"Ц", "Ts"},
            {"Ч", "Ch"}, {"Ш", "Sh"}, {"Щ", "Sh"}, {"Ъ", ""}, {"Ы", "I"}, {"Ь", ""},
            {"Э", "E"}, {"Ю", "Yu"}, {"Я", "Ya"},
            // o'zbek kirillining qo'shimcha harflari
            {"Ў", "O"}, {"Қ", "Q"}, {"Ғ", "G"}, {"Ҳ", "H"}
        };
        for (String[] p : pairs) {
            char upper = p[0].charAt(0);
            m.put(upper, p[1]);
            char lower = Character.toLowerCase(upper);
            m.put(lower, p[1].toLowerCase(Locale.ROOT));
        }
        return m;
    }

    private final UserRepository userRepository;
    private final Messages messages;
    private final TeacherRepository teacherRepository;
    private final TeacherService teacherService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;

    // ------------------------------------------------------------------
    // Foydalanuvchi yaratish
    // ------------------------------------------------------------------

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "User",
        summary = "'Yangi foydalanuvchi yaratildi: ' + #result.username",
        entityId = "#result.id", label = "#result.username")
    public UserResponse createUser(CreateUserRequest request) {
        assertCanGrantRole(requireCurrentUser(), request.getRole());
        String username = resolveUsername(request);
        validateEmailAndPhone(request.getEmail(), request.getPhone(), null);

        User user = User.builder()
            .firstName(request.getFirstName())
            .lastName(request.getLastName())
            .username(username)
            .password(passwordEncoder.encode(request.getPassword()))
            .role(request.getRole() != null ? request.getRole() : UserRole.TEACHER)
            .phone(normalizeBlank(request.getPhone()))
            .email(normalizeBlank(request.getEmail()))
            .isActive(request.getIsActive() != null ? request.getIsActive() : true)
            .build();

        User saved = userRepository.save(user);
        auditCreated(saved);
        // TEACHER roli tanlansa — profil shu yerda tug'iladi, aks holda
        // user ro'yxatda ko'rinadi-yu, /api/teachers da yo'q bo'lib qolardi.
        teacherService.syncTeacherProfile(saved);
        log.info("User created: id={}, username={}, role={}, by={}",
            saved.getId(), saved.getUsername(), saved.getRole(), currentUsername());
        return toResponse(saved);
    }

    /**
     * O'qituvchi profiliga YANGI login yaratadi (phase5-audit U-01).
     *
     * <p>Avval login band bo'lsa profil o'sha mavjud userga jimgina bog'lanardi —
     * roli, egaligi va boshqa profilga bog'langanligi tekshirilmasdan (SA/ACC
     * hisobini ham "o'g'irlash" mumkin edi). Endi bu yo'l faqat yaratadi:
     * <ul>
     *   <li>login band (registrsiz) — 409 {@code user.username.taken};</li>
     *   <li>profilda allaqachon login bor — 409 {@code teacher.user.alreadyLinked};</li>
     *   <li>parol siyosati (≥ 8) — 400 {@code user.password.size}.</li>
     * </ul>
     * Mavjud userni profilga bog'lash — faqat SUPER_ADMIN ning ta'mir yo'llari
     * ({@code /api/teachers/{userId}/ensure-profile}, {@code /api/admin/repair/…}).
     */
    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "User",
        summary = "'O''qituvchiga hisob yaratildi: ' + #result.username",
        entityId = "#result.id", label = "#result.username")
    public UserResponse createForTeacher(Long teacherId, CreateUserRequest request) {
        assertCanGrantRole(requireCurrentUser(), UserRole.TEACHER);
        Teacher teacher = teacherRepository.findById(teacherId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.teacher.notFound", teacherId)));

        if (teacher.getUser() != null) {
            throw new ConflictException("teacher.user.alreadyLinked", teacher.getUser().getUsername());
        }
        if (!PasswordPolicy.isValid(request.getPassword())) {
            throw CodedException.badRequest("user.password.size");
        }

        String firstName = request.getFirstName() != null
            ? request.getFirstName() : teacher.getFirstName();
        String lastName = request.getLastName() != null
            ? request.getLastName() : teacher.getLastName();

        String username;
        if (request.getUsername() != null && !request.getUsername().isBlank()) {
            username = request.getUsername().trim();
            if (userRepository.existsByUsernameIgnoreCase(username)) {
                throw new ConflictException("user.username.taken", username);
            }
        } else {
            username = generateUsername(firstName, lastName);
        }

        User user = User.builder()
            .firstName(firstName)
            .lastName(lastName)
            .username(username)
            .password(passwordEncoder.encode(request.getPassword()))
            .role(UserRole.TEACHER)
            .phone(request.getPhone() != null ? request.getPhone() : teacher.getPhone())
            .email(request.getEmail() != null ? request.getEmail() : teacher.getEmail())
            .isActive(true)
            .build();

        User saved = userRepository.save(user);
        auditCreated(saved);
        AuditContext.change("teacherId", null, teacherId);
        linkTeacherToUser(teacher, saved);
        return toResponse(saved);
    }

    /**
     * PUT /api/users/{id} — qisman yangilash.
     *
     * <p>Saqlangandan keyin Teacher profili sinxronlanadi: rol, ism-telefon va
     * FAOLLIK userdan ko'chiriladi. Rol TEACHER dan chiqsa profil O'CHIRILMAYDI —
     * faqat nofaol qilinadi.
     */
    @Transactional
    public UserResponse updateUser(Long id, UpdateUserRequest request) {
        User user = userRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(messages.get("error.user.notFound", id)));
        User actor = requireCurrentUser();
        assertCanManage(actor, user);
        assertCanGrantRole(actor, request.getRole());
        validateEmailAndPhone(request.getEmail(), request.getPhone(), id);

        AuditContext.label(user.getUsername());
        AuditContext.change("firstName", user.getFirstName(),
            request.getFirstName() != null ? request.getFirstName() : user.getFirstName());
        AuditContext.change("lastName", user.getLastName(),
            request.getLastName() != null ? request.getLastName() : user.getLastName());
        AuditContext.change("email", user.getEmail(),
            request.getEmail() != null ? normalizeBlank(request.getEmail()) : user.getEmail());
        AuditContext.change("phone", user.getPhone(),
            request.getPhone() != null ? normalizeBlank(request.getPhone()) : user.getPhone());
        if (request.getFirstName() != null) {
            user.setFirstName(request.getFirstName());
        }
        if (request.getLastName() != null) {
            user.setLastName(request.getLastName());
        }
        if (request.getEmail() != null) {
            user.setEmail(normalizeBlank(request.getEmail()));
        }
        if (request.getPhone() != null) {
            user.setPhone(normalizeBlank(request.getPhone()));
        }
        // Rol va faollik — PATCH /status dagi himoyalar bilan (U-04): avval bu yerda
        // to'g'ridan-to'g'ri yozilardi va o'zini bloklash, SA ni bloklash, o'z rolini
        // tushirish taqiqlari chetlab o'tilardi. Qiymat o'zgarmasa (eski frontend har
        // tahrirda role/isActive ni qayta yuboradi) hech qanday tekshiruv ishlamaydi.
        if (request.getRole() != null && request.getRole() != user.getRole()) {
            // O'z rolini o'zgartirish taqiqi oxirgi SUPER_ADMIN ni ham himoya qiladi:
            // SA rolini faqat BOSHQA (faol) SA o'zgartira oladi.
            if (actor.getId().equals(user.getId())) {
                throw CodedException.badRequest("user.role.self");
            }
            AuditContext.change("role", user.getRole(), request.getRole());
            user.setRole(request.getRole());
        }
        if (request.getIsActive() != null && request.getIsActive() != isActive(user)) {
            applyActive(actor, user, request.getIsActive());
        }

        User saved = userRepository.save(user);

        teacherService.syncTeacherProfile(saved);

        return toResponse(saved);
    }

    // ------------------------------------------------------------------
    // Ro'yxat (U-10)
    // ------------------------------------------------------------------

    /**
     * Filtr: {@code q} — login, ism, familiya, telefon, email bo'yicha (registrsiz qism);
     * {@code roles} — bittasi bo'lsa ham mos; {@code active} — faollik. Hammasi ixtiyoriy.
     */
    public record UserFilter(String q, Collection<UserRole> roles, Boolean active) {
    }

    /** Eski shakl ({@code page} yo'q): to'liq ro'yxat, id bo'yicha — avvalgi tartib. */
    @Transactional(readOnly = true)
    public List<UserResponse> listUsers(UserFilter filter) {
        return userRepository.findAll(spec(filter), Sort.by("id")).stream()
            .map(this::toResponse)
            .toList();
    }

    /** Server sahifalash: familiya, ism bo'yicha; {@code size} 1..200. */
    @Transactional(readOnly = true)
    public PageResponse<UserResponse> pageUsers(UserFilter filter, int page, int size) {
        int pageSize = Math.min(Math.max(size, 1), 200);
        Page<User> p = userRepository.findAll(spec(filter), PageRequest.of(Math.max(page, 0), pageSize,
            Sort.by("lastName", "firstName", "id")));
        return PageResponse.<UserResponse>builder()
            .content(p.getContent().stream().map(this::toResponse).toList())
            .pageNumber(p.getNumber()).pageSize(p.getSize())
            .totalElements(p.getTotalElements()).totalPages(p.getTotalPages()).last(p.isLast())
            .build();
    }

    private static Specification<User> spec(UserFilter f) {
        return (root, query, cb) -> {
            List<Predicate> and = new ArrayList<>();
            String q = SearchSpecs.normalize(f.q());
            if (q != null) {
                String pattern = SearchSpecs.containsPattern(q);
                and.add(cb.or(
                    SearchSpecs.containsIgnoreCase(cb, root.get("username"), pattern),
                    SearchSpecs.containsIgnoreCase(cb, root.get("firstName"), pattern),
                    SearchSpecs.containsIgnoreCase(cb, root.get("lastName"), pattern),
                    SearchSpecs.containsIgnoreCase(cb, root.get("phone"), pattern),
                    SearchSpecs.containsIgnoreCase(cb, root.get("email"), pattern)));
            }
            if (f.roles() != null && !f.roles().isEmpty()) {
                and.add(root.get("role").in(f.roles()));
            }
            if (f.active() != null) {
                // is_active NULL — eski yozuvlar, faol hisoblanadi (CustomUserDetailsService kabi)
                and.add(f.active()
                    ? cb.or(cb.isTrue(root.get("isActive")), cb.isNull(root.get("isActive")))
                    : cb.isFalse(root.get("isActive")));
            }
            return cb.and(and.toArray(Predicate[]::new));
        };
    }

    private String resolveUsername(CreateUserRequest request) {
        if (request.getUsername() != null && !request.getUsername().isBlank()) {
            String username = request.getUsername().trim();
            if (userRepository.existsByUsernameIgnoreCase(username)) {
                throw new ConflictException("user.username.taken", username);
            }
            return username;
        }
        return generateUsername(request.getFirstName(), request.getLastName());
    }

    // ------------------------------------------------------------------
    // Login (username) generatsiyasi
    // ------------------------------------------------------------------

    /**
     * Ism-familiyadan bo'sh login yasaydi: "Nigina Yunusova" -> "N.Yunusova".
     * Band bo'lsa oxiriga raqam qo'shiladi: N.Yunusova2, N.Yunusova3 ...
     * Tekshiruv registrga bog'liq emas.
     */
    public String generateUsername(String firstName, String lastName) {
        String base = buildUsernameBase(firstName, lastName);
        if (!userRepository.existsByUsernameIgnoreCase(base)) {
            return base;
        }
        for (int i = 2; i < MAX_USERNAME_ATTEMPTS; i++) {
            String candidate = base + i;
            if (!userRepository.existsByUsernameIgnoreCase(candidate)) {
                return candidate;
            }
        }
        throw new BadRequestException(messages.get("user.username.generateFailed"));
    }

    /** Taklif ko'rinishi: yaratmasdan, faqat ko'rsatish uchun. */
    public UsernamePreviewResponse previewUsername(String firstName, String lastName) {
        String base = buildUsernameBase(firstName, lastName);
        boolean available = !userRepository.existsByUsernameIgnoreCase(base);
        return UsernamePreviewResponse.builder()
            .username(available ? base : generateUsername(firstName, lastName))
            .available(available)
            .build();
    }

    /**
     * {Ism birinchi harfi}.{Familiya}. O'zbek harflari lotinga o'tkaziladi,
     * probel/defis/apostrof olib tashlanadi, [A-Za-z0-9.] dan tashqarisi tushiriladi.
     * Familiya bo'sh bo'lsa — to'liq ism ishlatiladi.
     */
    private String buildUsernameBase(String firstName, String lastName) {
        String first = normalizeNamePart(firstName);
        String last = normalizeNamePart(lastName);

        if (last.isEmpty() && first.isEmpty()) {
            throw new BadRequestException(messages.get("user.username.nameRequired"));
        }
        if (last.isEmpty()) {
            return capitalize(first);
        }
        if (first.isEmpty()) {
            return capitalize(last);
        }
        return Character.toUpperCase(first.charAt(0)) + "." + capitalize(last);
    }

    private static String normalizeNamePart(String raw) {
        if (raw == null) {
            return "";
        }
        return transliterate(raw.trim())
            // o'zbek apostroflari: o'->o, g'->g, ʻ va ʼ olib tashlanadi
            .replace('ʻ', '\'')
            .replace('ʼ', '\'')
            .replace('‘', '\'')
            .replace('’', '\'')
            .replace("'", "")
            .replace("-", "")
            .replaceAll("\\s+", "")
            .replaceAll("[^A-Za-z0-9.]", "");
    }

    /**
     * Kirill harflarni lotinga o'giradi: "Нигина Юнусова" -> "Nigina Yunusova".
     * Ko'p harfli almashtirishlar (Ю->Yu) qo'shni harf ham katta bo'lsa
     * to'liq katta yoziladi, ya'ni "ЮНУСОВА" -> "YUNUSOVA".
     */
    private static String transliterate(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            String mapped = CYRILLIC.get(c);
            if (mapped == null) {
                sb.append(c);
                continue;
            }
            if (mapped.length() > 1 && Character.isUpperCase(c) && nextIsUpper(raw, i)) {
                sb.append(mapped.toUpperCase(Locale.ROOT));
            } else {
                sb.append(mapped);
            }
        }
        return sb.toString();
    }

    private static boolean nextIsUpper(String s, int i) {
        for (int j = i + 1; j < s.length(); j++) {
            char c = s.charAt(j);
            if (Character.isLetter(c)) {
                return Character.isUpperCase(c);
            }
        }
        // Oxirgi harf bo'lsa — oldingisiga qarab qaror qilamiz
        for (int j = i - 1; j >= 0; j--) {
            char c = s.charAt(j);
            if (Character.isLetter(c)) {
                return Character.isUpperCase(c);
            }
        }
        return false;
    }

    /** Faqat birinchi harf katta; qolganiga TEGILMAYDI ("MacDonald" o'zgarmaydi). */
    private static String capitalize(String s) {
        if (s.isEmpty()) {
            return s;
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ------------------------------------------------------------------
    // Parolni tiklash
    // ------------------------------------------------------------------

    /**
     * Admin foydalanuvchiga vaqtinchalik parol beradi. Ochiq parol javobda
     * QAYTARILADI (admin xodimga og'zaki aytadi) va hech qachon logga yozilmaydi.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "User",
        summary = "'Parol tiklandi'",
        entityId = "#userId")
    public PasswordResetResponse resetPassword(Long userId) {
        User target = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.user.notFound", userId)));
        User actor = requireCurrentUser();

        if (actor.getId().equals(target.getId())) {
            throw new BadRequestException(messages.get("user.password.resetSelf"));
        }
        // ADMIN boshqa ADMIN parolini tiklab, ochiq parolni olib hisobini egallay
        // olardi (U-03). Endi ADMIN/SA hisoblarini faqat SUPER_ADMIN boshqaradi.
        assertCanManage(actor, target);

        String temporaryPassword = generateTemporaryPassword();
        target.setPassword(passwordEncoder.encode(temporaryPassword));
        // Eski access tokenlar ham shu zahoti bekor (U-05), refresh — pastda.
        target.bumpTokenVersion();
        userRepository.save(target);

        int revoked = refreshTokenRepository.revokeAllByUserId(target.getId());

        log.info("Password reset: target={} (id={}), by={} (id={}), revokedSessions={}",
            target.getUsername(), target.getId(), actor.getUsername(), actor.getId(), revoked);

        return PasswordResetResponse.builder()
            .username(target.getUsername())
            .temporaryPassword(temporaryPassword)
            .build();
    }

    /**
     * PUT /api/users/{id}/password — admin foydalanuvchiga yangi parol qo'yadi.
     * SUPER_ADMIN parolini faqat SUPER_ADMIN o'zgartiradi; eski sessiyalar
     * {@link #resetPassword} dagidek bekor qilinadi.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "User",
        summary = "'Parol o''zgartirildi'",
        entityId = "#userId")
    public void setPassword(Long userId, String newPassword) {
        User target = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.user.notFound", userId)));
        assertCanManage(requireCurrentUser(), target);
        if (!PasswordPolicy.isValid(newPassword)) {
            throw CodedException.badRequest("user.password.size");
        }

        target.setPassword(passwordEncoder.encode(newPassword));
        target.bumpTokenVersion();
        userRepository.save(target);
        refreshTokenRepository.revokeAllByUserId(target.getId());
    }

    private static String generateTemporaryPassword() {
        StringBuilder sb = new StringBuilder(TEMP_PASSWORD_LENGTH);
        for (int i = 0; i < TEMP_PASSWORD_LENGTH; i++) {
            sb.append(PASSWORD_ALPHABET.charAt(RANDOM.nextInt(PASSWORD_ALPHABET.length())));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Faollashtirish / nofaol qilish
    // ------------------------------------------------------------------

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "User",
        summary = "(#active ? 'Foydalanuvchi faollashtirildi: ' : 'Foydalanuvchi nofaol qilindi: ') + #result.username",
        entityId = "#userId", label = "#result.username")
    public UserResponse setActive(Long userId, boolean active) {
        User target = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.user.notFound", userId)));
        User actor = requireCurrentUser();
        assertCanManage(actor, target);

        int revoked = applyActive(actor, target, active);
        userRepository.save(target);

        // Bloklangan o'qituvchi /api/teachers ro'yxatida faol bo'lib qolmasin;
        // blokdan chiqarilsa qaytadan ACTIVE bo'ladi.
        teacherService.syncTeacherProfile(target);

        log.info("User {}: target={} (id={}), by={}, revokedSessions={}",
            active ? "activated" : "deactivated",
            target.getUsername(), target.getId(), actor.getUsername(), revoked);

        return toResponse(target);
    }

    // ------------------------------------------------------------------
    // Yordamchi
    // ------------------------------------------------------------------

    /**
     * Rasm yuklash kabi controller darajasidagi amallar uchun: joriy
     * foydalanuvchi {@code userId} hisobini o'zgartira oladimi.
     */
    public void assertManageable(Long userId) {
        User target = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.user.notFound", userId)));
        assertCanManage(requireCurrentUser(), target);
    }

    /**
     * ADMIN va SUPER_ADMIN hisoblarini faqat SUPER_ADMIN boshqaradi: tahrir, parol,
     * rol, faollik, rasm (phase5-audit Q2, U-03). Avval faqat SA himoyalangan edi —
     * ADMIN boshqa ADMIN ning parolini tiklab, hisobini egallay olardi.
     */
    private void assertCanManage(User actor, User target) {
        if (isPrivileged(target.getRole()) && actor.getRole() != UserRole.SUPER_ADMIN) {
            throw CodedException.forbidden("user.manage.adminProtected");
        }
    }

    /**
     * Rol berish huquqi:
     * <ul>
     *   <li>STUDENT/PARENT — hech kimga (Q1: ularning logini bloklangan, kabinet yo'q);</li>
     *   <li>ADMIN/SUPER_ADMIN — faqat SUPER_ADMIN (Q2).</li>
     * </ul>
     */
    private void assertCanGrantRole(User actor, UserRole role) {
        if (role == null) {
            return;
        }
        if (role == UserRole.STUDENT || role == UserRole.PARENT) {
            throw CodedException.forbidden("user.role.notAllowed", role.name());
        }
        if (isPrivileged(role) && actor.getRole() != UserRole.SUPER_ADMIN) {
            throw CodedException.forbidden("user.role.adminGrant", role.name());
        }
    }

    private static boolean isPrivileged(UserRole role) {
        return role == UserRole.SUPER_ADMIN || role == UserRole.ADMIN;
    }

    private static boolean isActive(User user) {
        return !Boolean.FALSE.equals(user.getIsActive());
    }

    /**
     * Faollikni o'zgartirish — PATCH /status ham, PUT ham shu yerdan o'tadi (U-04).
     * O'zini bloklash va SUPER_ADMIN ni bloklash taqiqlanadi; bloklanganda barcha
     * refresh tokenlar bekor qilinadi (access token esa user nofaol bo'lgani uchun
     * keyingi so'rovda o'zi rad etiladi).
     *
     * @return bekor qilingan sessiyalar soni
     */
    private int applyActive(User actor, User target, boolean active) {
        AuditContext.change("isActive", target.getIsActive(), active);
        if (!active) {
            if (actor.getId().equals(target.getId())) {
                throw new BadRequestException(messages.get("user.status.selfDeactivate"));
            }
            if (target.getRole() == UserRole.SUPER_ADMIN) {
                throw new ForbiddenException(messages.get("user.status.superAdmin"));
            }
        }
        target.setIsActive(active);
        return active ? 0 : refreshTokenRepository.revokeAllByUserId(target.getId());
    }

    /** Audit: yangi foydalanuvchi maydonlari (parol hech qachon yozilmaydi). */
    private static void auditCreated(User u) {
        AuditContext.change("username", null, u.getUsername());
        AuditContext.change("firstName", null, u.getFirstName());
        AuditContext.change("lastName", null, u.getLastName());
        AuditContext.change("role", null, u.getRole());
        AuditContext.change("phone", null, u.getPhone());
        AuditContext.change("email", null, u.getEmail());
        AuditContext.change("isActive", null, u.getIsActive());
    }

    /** Email va telefon takrorlanmasin (bo'sh bo'lmasa). */
    private void validateEmailAndPhone(String email, String phone, Long excludeUserId) {
        String cleanEmail = normalizeBlank(email);
        if (cleanEmail != null) {
            userRepository.findByEmail(cleanEmail)
                .filter(u -> excludeUserId == null || !u.getId().equals(excludeUserId))
                .ifPresent(u -> {
                    throw new BadRequestException(messages.get("user.email.taken", cleanEmail));
                });
        }
        String cleanPhone = normalizeBlank(phone);
        if (cleanPhone != null) {
            userRepository.findByPhone(cleanPhone)
                .filter(u -> excludeUserId == null || !u.getId().equals(excludeUserId))
                .ifPresent(u -> {
                    throw new BadRequestException(messages.get("user.phone.taken", cleanPhone));
                });
        }
    }

    private static String normalizeBlank(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private User requireCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) {
            throw new ForbiddenException(messages.get("error.auth.required"));
        }
        return userRepository.findByUsername(auth.getName())
            .orElseThrow(() -> new ForbiddenException(messages.get("error.auth.currentUserNotFound")));
    }

    private String currentUsername() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : "system";
    }

    private void linkTeacherToUser(Teacher teacher, User user) {
        if (teacher.getUser() == null || !teacher.getUser().getId().equals(user.getId())) {
            teacher.setUser(user);
            teacherRepository.save(teacher);
        }
    }

    public UserResponse toResponse(User u) {
        return UserResponse.builder()
            .id(u.getId())
            .username(u.getUsername())
            .email(u.getEmail())
            .firstName(u.getFirstName())
            .lastName(u.getLastName())
            .phone(u.getPhone())
            .role(u.getRole())
            .isActive(u.getIsActive())
            .lastLogin(u.getLastLogin())
            .createdAt(u.getCreatedAt())
            .photoUrl(u.getPhotoUrl())
            .build();
    }
}
