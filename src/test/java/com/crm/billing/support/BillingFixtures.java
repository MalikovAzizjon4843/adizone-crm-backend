package com.crm.billing.support;

import com.crm.entity.CashRegister;
import com.crm.entity.CashRegisterMember;
import com.crm.entity.Course;
import com.crm.entity.Group;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.Teacher;
import com.crm.entity.User;
import com.crm.entity.enums.CashRegisterKind;
import com.crm.entity.enums.CashRegisterStatus;
import com.crm.entity.enums.GroupStatus;
import com.crm.entity.enums.PaymentType;
import com.crm.entity.enums.StudentStatus;
import com.crm.entity.enums.UserRole;
import com.crm.repository.CashRegisterMemberRepository;
import com.crm.repository.CashRegisterRepository;
import com.crm.repository.CourseRepository;
import com.crm.repository.GroupRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import com.crm.repository.TeacherRepository;
import com.crm.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Billing testlari uchun ma'lumot: kurs, guruh, o'quvchi, yozilma, kassa.
 * Har chaqiruv o'z tranzaksiyasida saqlaydi va id qaytaradi — test keyin
 * o'zi tanlagan tranzaksiyada qayta o'qiydi.
 */
@RequiredArgsConstructor
public class BillingFixtures {

    private static final AtomicInteger SEQ = new AtomicInteger();

    /** Testlar tozalaydigan jadvallar (FK tekshiruvi vaqtincha o'chiriladi). */
    private static final List<String> TABLES = List.of(
        "enrollment_transfer_links", "balance_transactions", "billing_periods", "income", "payments", "cash_transactions",
        "book_stock_movements", "book_gifts", "book_sale_lines", "book_sales", "book_supplier_payments",
        "book_receipt_lines", "book_receipts", "book_suppliers", "book_items", "study_levels",
        "cash_handover_lines", "cash_handovers", "cash_register_members", "cash_registers", "bonus_penalties", "attendance", "student_status_history",
        "student_groups", "students", "group_schedule_days", "timetable", "groups", "courses", "teachers",
        "billing_held_applications", "billing_job_runs", "billing_migration_runs", "audit_logs",
        "meta_webhook_events", "meta_ads", "utm_links",
        "lead_assignments", "lead_status_history", "lead_comments", "lead_notes", "tasks", "leads",
        "holidays", "lesson_exceptions", "director_daily_stats", "director_digest_log",
        "payroll", "salary_rule_kpi_tiers", "salary_rules", "teacher_kpi_monthly",
        "exam_results", "exam_registrations", "exams", "contracts", "contract_templates",
        "contract_number_counters", "notice_reads", "notice_target_roles", "notices",
        "lesson_substitutions", "leave_requests", "attendance_unlock_requests",
        "homework_submissions", "homeworks", "group_transfer_batches", "expenses",
        "app_notification_prefs", "app_notice_reads", "app_identity_students", "app_identities", "app_link_attempts", "telegram_updates",
        "student_parents", "parents",
        "appeal_messages", "appeals", "bot_conversations",
        "call_recordings", "call_requests", "calls", "call_exclusions", "call_devices",
        "absence_notices", "app_link_requests", "telegram_outbox",
        "message_attachments", "messages", "conversation_participants", "conversations", "user_notifications");

    private final CourseRepository courseRepository;
    private final GroupRepository groupRepository;
    private final StudentRepository studentRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final CashRegisterRepository cashRegisterRepository;
    private final CashRegisterMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final TeacherRepository teacherRepository;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;

    private Boolean postgres;

    public void wipe() {
        if (isPostgres()) {
            // pgtest: FK tekshiruvini o'chirib bo'lmaydi (superuser kerak) — bitta TRUNCATE.
            // CASCADE ro'yxatdagilarga FK bilan bog'langan test jadvallarini ham tozalaydi
            // (contracts, homework_submissions ...); users ga tegmaydi — unda FK yo'q.
            jdbc.execute("TRUNCATE TABLE " + String.join(", ", TABLES) + " CASCADE");
            return;
        }
        jdbc.execute("SET REFERENTIAL_INTEGRITY FALSE");
        try {
            for (String table : TABLES) {
                jdbc.execute("TRUNCATE TABLE " + table);
            }
        } finally {
            jdbc.execute("SET REFERENTIAL_INTEGRITY TRUE");
        }
    }

    private boolean isPostgres() {
        if (postgres == null) {
            postgres = jdbc.execute((ConnectionCallback<Boolean>) c ->
                c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("postgres"));
        }
        return postgres;
    }

    public Long course(long monthlyPrice) {
        return course(monthlyPrice, null);
    }

    public Long course(long monthlyPrice, Long lessonPrice) {
        return tx.execute(s -> courseRepository.save(Course.builder()
            .courseName("Kurs " + SEQ.incrementAndGet())
            .durationMonths(6)
            .lessonsCount(48)
            .monthlyPrice(BigDecimal.valueOf(monthlyPrice))
            .lessonPrice(lessonPrice != null ? BigDecimal.valueOf(lessonPrice) : null)
            .build()).getId());
    }

    public Long group(Long courseId) {
        return group(courseId, GroupStatus.ACTIVE);
    }

    public Long group(Long courseId, GroupStatus status) {
        return group(courseId, status, null);
    }

    public Long group(Long courseId, GroupStatus status, Long teacherId) {
        return tx.execute(s -> groupRepository.save(Group.builder()
            .groupName("Guruh " + SEQ.incrementAndGet())
            .course(courseRepository.findById(courseId).orElseThrow())
            .teacher(teacherId != null ? teacherRepository.findById(teacherId).orElseThrow() : null)
            .startDate(LocalDate.of(2026, 1, 1))
            .status(status)
            .maxStudents(100)
            .build()).getId());
    }

    public Long teacher() {
        int n = SEQ.incrementAndGet();
        return tx.execute(s -> teacherRepository.save(Teacher.builder()
            .firstName("Ustoz" + n)
            .lastName("Karimov")
            .phone("+99891" + String.format("%07d", n))
            .build()).getId());
    }

    public Long student() {
        int n = SEQ.incrementAndGet();
        return tx.execute(s -> studentRepository.save(Student.builder()
            .firstName("Ali" + n)
            .lastName("Valiyev")
            .phone("+99890" + String.format("%07d", n))
            .status(StudentStatus.ACTIVE)
            .build()).getId());
    }

    /** Yozilma qurilishi — kerakli maydonlarni test o'zi beradi. */
    public EnrollmentBuilder enrollment(Long studentId, Long groupId) {
        return new EnrollmentBuilder(studentId, groupId);
    }

    /**
     * ADMIN kassa (V86). Standart test foydalanuvchilari {@code test-admin} va {@code test-accountant} unga a'zo —
     * mavjud testlar avvalgidek istalgan fixture kassaga to'lov qabul qiladi. A'zolik qoidasini tekshiradigan
     * testlar {@link #bareRegister} va {@link #member} dan foydalanadi.
     */
    public Long cashRegister(boolean acceptOnline) {
        Long id = bareRegister(acceptOnline);
        member(id, user(UserRole.ADMIN, "test-admin"));
        member(id, user(UserRole.ACCOUNTANT, "test-accountant"));
        return id;
    }

    /** A'zosiz ADMIN kassa. */
    public Long bareRegister(boolean acceptOnline) {
        return register(CashRegisterKind.ADMIN, acceptOnline);
    }

    /** Direktor kassasi (faqat SA ko'radi; oylik, qaytarish, strategik xarajat, topshirish qabuli). */
    public Long directorRegister() {
        return register(CashRegisterKind.DIRECTOR, true);
    }

    private Long register(CashRegisterKind kind, boolean acceptOnline) {
        return tx.execute(s -> {
            CashRegister r = new CashRegister();
            r.setName((kind == CashRegisterKind.DIRECTOR ? "Direktor kassasi " : "Kassa ") + SEQ.incrementAndGet());
            r.setStatus(CashRegisterStatus.ACTIVE);
            r.setAcceptOnlinePayment(acceptOnline);
            r.setKind(kind);
            return cashRegisterRepository.save(r).getId();
        });
    }

    public void member(Long registerId, Long userId) {
        tx.executeWithoutResult(s -> {
            if (!memberRepository.existsByCashRegisterIdAndUserId(registerId, userId)) {
                memberRepository.save(CashRegisterMember.builder().cashRegisterId(registerId).userId(userId).build());
            }
        });
    }

    /** Foydalanuvchi (bo'lmasa yaratiladi) — id. */
    public Long user(UserRole role, String username) {
        return tx.execute(s -> userRepository.findByUsername(username).orElseGet(() -> userRepository.save(User.builder()
            .username(username)
            .password("x")
            .firstName("Test")
            .lastName(username)
            .role(role)
            .build())).getId());
    }

    /** Berilgan foydalanuvchi sifatida kirish (a'zolik testlari uchun). */
    public void loginAs(String username, UserRole role) {
        user(role, username);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            username, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }

    /** Test foydalanuvchisi va SecurityContext (joriy thread uchun). */
    public void loginAs(UserRole role) {
        String username = "test-" + role.name().toLowerCase();
        tx.executeWithoutResult(s -> {
            if (userRepository.findByUsername(username).isEmpty()) {
                userRepository.save(User.builder()
                    .username(username)
                    .password("x")
                    .firstName("Test")
                    .lastName(role.name())
                    .role(role)
                    .build());
            }
        });
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            username, null, List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }

    public final class EnrollmentBuilder {
        private final Long studentId;
        private final Long groupId;
        private PaymentType paymentType = PaymentType.MONTHLY;
        private LocalDate paymentStartDate = LocalDate.of(2026, 9, 15);
        private BigDecimal discount = BigDecimal.ZERO;
        private BigDecimal override;
        private BigDecimal lessonPrice;
        private boolean trial;

        private EnrollmentBuilder(Long studentId, Long groupId) {
            this.studentId = studentId;
            this.groupId = groupId;
        }

        public EnrollmentBuilder start(LocalDate date) {
            this.paymentStartDate = date;
            return this;
        }

        public EnrollmentBuilder discount(String percent) {
            this.discount = new BigDecimal(percent);
            return this;
        }

        public EnrollmentBuilder override(long fee) {
            this.override = BigDecimal.valueOf(fee);
            return this;
        }

        public EnrollmentBuilder perLesson(long price) {
            this.paymentType = PaymentType.PER_LESSON;
            this.lessonPrice = BigDecimal.valueOf(price);
            return this;
        }

        public EnrollmentBuilder trial() {
            this.trial = true;
            return this;
        }

        public Long save() {
            return tx.execute(s -> studentGroupRepository.save(StudentGroup.builder()
                .student(studentRepository.findById(studentId).orElseThrow())
                .group(groupRepository.findById(groupId).orElseThrow())
                .joinDate(paymentStartDate)
                .paymentStartDate(paymentStartDate)
                .paymentType(paymentType)
                .discountPercentage(discount)
                .monthlyPriceOverride(override)
                .lessonPrice(lessonPrice)
                .isTrial(trial)
                .isActive(true)
                .balance(BigDecimal.ZERO)
                .build()).getId());
        }
    }
}
