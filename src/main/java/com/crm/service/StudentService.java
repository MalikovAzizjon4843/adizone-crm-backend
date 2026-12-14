package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.AuditDiff;
import com.crm.audit.Audited;
import com.crm.config.Messages;
import com.crm.dto.request.BalanceAdjustRequest;
import com.crm.dto.request.BalanceTransferRequest;
import com.crm.dto.request.FreezeStudentRequest;
import com.crm.dto.request.StudentParentRequest;
import com.crm.dto.request.StudentRequest;
import com.crm.dto.request.TransferGroupRequest;
import com.crm.dto.request.StudentCreateAndAddRequest;
import com.crm.dto.request.UnfreezeStudentRequest;
import com.crm.dto.response.*;
import com.crm.entity.Course;
import com.crm.entity.Group;
import com.crm.entity.Parent;
import com.crm.entity.Payment;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.StudentParent;
import com.crm.entity.StudentStatusHistory;
import com.crm.entity.User;
import com.crm.entity.enums.AttendanceStatus;
import com.crm.entity.enums.MarketingSource;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.PaymentType;
import com.crm.entity.enums.StudentStatus;
import com.crm.entity.enums.StudyFormat;
import com.crm.exception.BadRequestException;
import com.crm.exception.CodedException;
import com.crm.billing.BillingSnapshotService;
import com.crm.billing.BillingStatusService;
import com.crm.billing.EnrollmentLifecycleService;
import com.crm.billing.EnrollmentPricing;
import com.crm.exception.DuplicateResourceException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.util.SourceCatalog;
import com.crm.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class StudentService {

    private final StudentRepository studentRepository;
    private final Messages messages;
    private final StudentParentRepository studentParentRepository;
    private final ParentRepository parentRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final GroupRepository groupRepository;
    private final PaymentRepository paymentRepository;
    private final AttendanceRepository attendanceRepository;
    private final StudentStatusHistoryRepository studentStatusHistoryRepository;
    private final PaymentScheduleService paymentScheduleService;
    private final TeacherAccessService teacherAccessService;
    private final BalanceTransactionService balanceTransactionService;
    private final EnrollmentLifecycleService enrollmentLifecycleService;
    private final BillingStatusService billingStatusService;
    private final BillingSnapshotService billingSnapshotService;
    private final com.crm.billing.StudentStatusService studentStatusService;
    private final StudentRosterService studentRosterService;
    private final jakarta.persistence.EntityManager entityManager;
    private final EnrollmentAudit enrollmentAudit;

    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status) {
        return getAllStudents(page, size, search, status, null);
    }

    /**
     * {@code source} (V79) — vergul bilan bir nechta, registrsiz; {@code UNKNOWN} — manbasizlar.
     * Berilsa barcha filtrlar BIRGA qo'llanadi (Specification); berilmasa avvalgi so'rovlar o'zgarmaydi.
     */
    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status,
                                                        String source) {
        return getAllStudents(page, size, search, status, source, null);
    }

    /**
     * {@code trial}: true — ochiq sinov yozilmasi bor (faol, muzlatilmagan), false — yo'q. "Faol" kartasi —
     * {@code status=ACTIVE&trial=false}, "Sinovda" — {@code status=ACTIVE&trial=true} (statistika bilan bir xil ta'rif).
     */
    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status,
                                                        String source, Boolean trial) {
        return getAllStudents(page, size, search, status, source, trial, null);
    }

    /**
     * {@code lastTeacherId}: joriy guruhi yo'q va oxirgi YOPILGAN yozilmasi shu o'qituvchining guruhida bo'lgan
     * o'quvchilar ({@code lastGroup} bilan bir xil qoida — {@link StudentRosterService#lastEnrollment}).
     */
    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status,
                                                        String source, Boolean trial, Long lastTeacherId) {
        return getAllStudents(page, size, search, status, source, trial, lastTeacherId, null, null);
    }

    /**
     * {@code sinceFrom} / {@code sinceTo} — "o'quvchi bo'lgan sana" ({@link StudentSince}) oralig'i, ikkala chegara
     * ham kiradi. Berilsa boshqa filtrlar bilan birga Specification yo'lidan o'tadi.
     */
    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status,
                                                        String source, Boolean trial, Long lastTeacherId,
                                                        LocalDate sinceFrom, LocalDate sinceTo) {
        return getAllStudents(page, size, search, status, source, trial, lastTeacherId, sinceFrom, sinceTo,
            null, null, null, null);
    }

    /**
     * {@code leftFrom}/{@code leftTo} — {@code leftAt}, {@code frozenFrom}/{@code frozenTo} — {@code frozenAt}
     * ({@link StudentExitDates}) oralig'i, ikkala chegara kiradi, teskari oraliq — 400. Saralash: {@code status=LEFT}
     * — {@code leftAt DESC}, {@code status=FROZEN} — {@code frozenAt DESC} (sanasizlar oxirida), qolganlari —
     * {@code createdAt DESC}.
     */
    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> getAllStudents(int page, int size, String search, StudentStatus status,
                                                        String source, Boolean trial, Long lastTeacherId,
                                                        LocalDate sinceFrom, LocalDate sinceTo,
                                                        LocalDate leftFrom, LocalDate leftTo,
                                                        LocalDate frozenFrom, LocalDate frozenTo) {
        validateSinceRange(sinceFrom, sinceTo);
        validateExitRanges(leftFrom, leftTo, frozenFrom, frozenTo);
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        Page<Student> studentPage;

        var teacherScope = teacherAccessService.resolveTeacherScope();
        boolean sinceFiltered = sinceFrom != null || sinceTo != null;
        boolean exitFiltered = leftFrom != null || leftTo != null || frozenFrom != null || frozenTo != null;
        boolean exitSorted = status == StudentStatus.LEFT || status == StudentStatus.FROZEN;
        if ((source != null && !source.isBlank()) || trial != null || lastTeacherId != null || sinceFiltered
                || exitFiltered || exitSorted) {
            var spec = filterSpec(search, status, source, trial, teacherScope.map(t -> t.getId()).orElse(null),
                    lastTeacherId)
                .and(StudentSince.between(sinceFrom, sinceTo))
                .and(StudentExitDates.leftBetween(leftFrom, leftTo))
                .and(StudentExitDates.frozenBetween(frozenFrom, frozenTo));
            if (status == StudentStatus.LEFT) {
                spec = spec.and(StudentExitDates.orderByLeftAtDesc());
                pageable = PageRequest.of(page, size);
            } else if (status == StudentStatus.FROZEN) {
                spec = spec.and(StudentExitDates.orderByFrozenAtDesc());
                pageable = PageRequest.of(page, size);
            }
            studentPage = studentRepository.findAll(spec, pageable);
        } else if (teacherScope.isPresent()) {
            Long teacherId = teacherScope.get().getId();
            if (search != null && !search.isBlank()) {
                studentPage = studentRepository.searchDistinctActiveByTeacherId(
                    teacherId, search.trim(), pageable);
            } else if (status != null) {
                studentPage = studentRepository.findDistinctActiveByTeacherIdAndStatus(
                    teacherId, status, pageable);
            } else {
                studentPage = studentRepository.findDistinctActiveByTeacherId(teacherId, pageable);
            }
        } else if (search != null && !search.isBlank()) {
            studentPage = studentRepository.searchStudents(search, pageable);
        } else if (status != null) {
            studentPage = studentRepository.findByStatus(status, pageable);
        } else {
            studentPage = studentRepository.findAll(pageable);
        }

        List<StudentResponse> content = toListResponses(studentPage.getContent());

        return PageResponse.<StudentResponse>builder()
            .content(content)
            .pageNumber(page)
            .pageSize(size)
            .totalElements(studentPage.getTotalElements())
            .totalPages(studentPage.getTotalPages())
            .last(studentPage.isLast())
            .build();
    }

    @Transactional(readOnly = true)
    public StudentDetailResponse getStudentById(Long id) {
        teacherAccessService.assertOwnsStudent(id);
        Student student = findById(id);
        return toDetailResponse(student);
    }

    @Transactional(readOnly = true)
    public List<StudentResponse> getArchivedStudents() {
        return studentRepository.findArchivedOrFrozenWithDebt().stream()
            .map(this::toResponse)
            .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<StudentDetailResponse.GroupSummary> getStudentGroupHistory(Long studentId) {
        findById(studentId);
        return studentGroupRepository.findByStudentIdOrderByJoinDateDesc(studentId).stream()
            .map(this::toGroupSummary)
            .collect(Collectors.toList());
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Student",
        summary = "'Yangi o''quvchi qo''shildi: ' + #result.firstName + ' ' + #result.lastName",
        entityId = "#result.id",
        label = "#result.firstName + ' ' + #result.lastName")
    public StudentResponse createStudent(StudentRequest request) {
        if (studentRepository.findByPhone(request.getPhone()).isPresent()) {
            throw new DuplicateResourceException(
                messages.get("student.phone.duplicate", request.getPhone()));
        }

        Student student = buildFromRequest(new Student(), request, true);

        if (request.getAdmissionNumber() == null || request.getAdmissionNumber().isBlank()) {
            student.setAdmissionNumber(generateNextAdmissionNumber());
        } else {
            student.setAdmissionNumber(request.getAdmissionNumber().trim());
        }

        // Set admission date if not provided:
        if (request.getAdmissionDate() == null) {
            student.setAdmissionDate(LocalDate.now());
        } else {
            student.setAdmissionDate(request.getAdmissionDate());
        }

        // Default status if not provided:
        if (request.getStatus() == null || request.getStatus().isBlank()) {
            student.setStatus(StudentStatus.ACTIVE);
        }


        if (request.getReferralStudentId() != null) {
            Student referral = findById(request.getReferralStudentId());
            student.setReferralStudent(referral);
        }

        Student saved = studentRepository.save(student);
        applyCreatorAttribution(saved, null);
        studentRepository.save(saved);
        syncParents(saved, request.getParents(), request.getParentPhone());
        if (request.getGroupId() != null) {
            addStudentToGroupIfNeeded(saved, request.getGroupId(), request.getStudyFormat());
        }

        Student created = findById(saved.getId());
        AuditDiff.created(auditState(created));
        AuditContext.change("groupId", null, request.getGroupId());
        return toResponse(created);
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Student",
        summary = "'O''quvchi ma''lumoti o''zgartirildi: ' + #result.firstName + ' ' + #result.lastName",
        entityId = "#id",
        label = "#result.firstName + ' ' + #result.lastName")
    public StudentResponse updateStudent(Long id, StudentRequest request) {
        Student student = findById(id);
        StudentStatus statusBefore = student.getStatus();
        // Audit: eski holat (ism, telefon, manba, status, ...) — oxirida yangisi bilan solishtiriladi
        Map<String, Object> auditBefore = auditState(student);

        studentRepository.findByPhone(request.getPhone())
            .filter(s -> !s.getId().equals(id))
            .ifPresent(s -> {
                throw new DuplicateResourceException(messages.get("student.phone.usedByOther"));
            });

        buildFromRequest(student, request, false);

        if (request.getReferralStudentId() != null) {
            Student referral = findById(request.getReferralStudentId());
            student.setReferralStudent(referral);
        } else {
            student.setReferralStudent(null);
        }

        if (request.getParents() != null || (request.getParentPhone() != null && !request.getParentPhone().isBlank())) {
            syncParents(student, request.getParents(), request.getParentPhone());
        }

        if (request.getGroupId() != null) {
            Group target = groupRepository.findById(request.getGroupId())
                .orElse(null);
            if (target != null) {
                // Guruh almashsa va format berilmagan bo'lsa — yopilayotgan
                // yozuvdan meros olinadi, aks holda u jimgina yo'qolardi.
                StudyFormat format = request.getStudyFormat();
                for (StudentGroup sg : studentGroupRepository.findActiveByStudentId(student.getId())) {
                    if (sg.getGroup().getId().equals(target.getId())) {
                        // O'sha guruh: yangi yozuv ochilmaydi (addStudentToGroupIfNeeded
                        // erta qaytadi), shuning uchun formatni shu yerda yangilaymiz.
                        if (format != null) {
                            sg.setStudyFormat(format);
                            studentGroupRepository.save(sg);
                        }
                        continue;
                    }
                    if (format == null) {
                        format = sg.getStudyFormat();
                    }
                    // Eski yozilma umumiy yopish yo'li bilan (accrual, exit sanasi/sababi, snapshot)
                    enrollmentLifecycleService.leave(student.getId(), sg.getGroup().getId(),
                        "TRANSFERRED", "Tahrirda guruh almashtirildi: " + target.getGroupName(),
                        com.crm.entity.enums.ExitReasonCode.TRANSFERRED);
                }
                addStudentToGroupIfNeeded(student, target.getId(), format);
            }
        }

        // Qo'lda yuborilgan status yozilmalarga zid bo'lsa (masalan faol guruh bor, LEFT) — qoida ustun
        studentStatusService.sync(student);
        studentRepository.save(student);
        studentStatusService.recordIfChanged(student, statusBefore, "PROFILE_UPDATE", null);
        Student updated = findById(student.getId());
        AuditDiff.compareMaps(auditBefore, auditState(updated));
        return toResponse(updated);
    }

    public String generateNextAdmissionNumber() {
        return generateAdmissionNumber();
    }

    public void syncParentFromPhone(Student student, String parentPhone, String address) {
        if (parentPhone == null || parentPhone.isBlank()) {
            return;
        }
        StudentParentRequest parent = new StudentParentRequest();
        parent.setPhone(parentPhone.trim());
        parent.setAddress(address);
        parent.setRelation("OTHER");
        parent.setIsPrimary(true);
        syncParents(student, List.of(parent), null);
    }

    private String generateAdmissionNumber() {
        int next = 1;
        Optional<String> latest = studentRepository.findLatestAutoAdmissionNumber();
        if (latest.isPresent()) {
            String value = latest.get();
            int dash = value.indexOf('-');
            if (dash >= 0 && dash < value.length() - 1) {
                try {
                    next = Integer.parseInt(value.substring(dash + 1)) + 1;
                } catch (NumberFormatException ignored) {
                    next = (int) studentRepository.count() + 1;
                }
            }
        }
        return String.format("0-%06d", next);
    }

    private void syncParents(Student student, List<StudentParentRequest> parents, String legacyParentPhone) {
        List<StudentParentRequest> items = new ArrayList<>();
        if (parents != null) {
            items.addAll(parents);
        }
        if (items.isEmpty() && legacyParentPhone != null && !legacyParentPhone.isBlank()) {
            StudentParentRequest legacy = new StudentParentRequest();
            legacy.setPhone(legacyParentPhone.trim());
            legacy.setRelation("OTHER");
            legacy.setIsPrimary(true);
            items.add(legacy);
        }
        if (items.isEmpty()) {
            return;
        }

        boolean hasPrimary = items.stream().anyMatch(p -> Boolean.TRUE.equals(p.getIsPrimary()));
        for (int i = 0; i < items.size(); i++) {
            StudentParentRequest pr = items.get(i);
            if (pr.getPhone() == null || pr.getPhone().isBlank()) {
                continue;
            }
            String phone = pr.getPhone().trim();
            String fullName = resolveParentFullName(pr);
            if (fullName.isBlank()) {
                fullName = "Ota-ona";
            }
            String relation = pr.getRelation() != null && !pr.getRelation().isBlank()
                ? pr.getRelation().trim().toUpperCase(Locale.ROOT) : "OTHER";
            boolean isPrimary = Boolean.TRUE.equals(pr.getIsPrimary())
                || (!hasPrimary && i == 0);

            Parent parent = parentRepository.findByPhone(phone).orElse(null);
            if (parent == null) {
                parent = Parent.builder()
                    .fullName(fullName)
                    .phone(phone)
                    .address(pr.getAddress())
                    .relation(relation)
                    .isActive(true)
                    .build();
            } else {
                parent.setFullName(fullName);
                if (pr.getAddress() != null && !pr.getAddress().isBlank()) {
                    parent.setAddress(pr.getAddress());
                }
                parent.setRelation(relation);
                parent.setIsActive(true);
            }
            parent = parentRepository.save(parent);

            if (!studentParentRepository.existsByStudentIdAndParentId(student.getId(), parent.getId())) {
                studentParentRepository.save(StudentParent.builder()
                    .student(student)
                    .parent(parent)
                    .relation(relation)
                    .isPrimary(isPrimary)
                    .build());
            }

            if (isPrimary || student.getParentPhone() == null || student.getParentPhone().isBlank()) {
                student.setParentPhone(phone);
            }
        }
        studentRepository.save(student);
    }

    private static String resolveParentFullName(StudentParentRequest pr) {
        if (pr.getFullName() != null && !pr.getFullName().isBlank()) {
            return pr.getFullName().trim();
        }
        String first = pr.getFirstName() != null ? pr.getFirstName().trim() : "";
        String last = pr.getLastName() != null ? pr.getLastName().trim() : "";
        return (first + " " + last).trim();
    }

    /**
     * Billing v2 (§6.8): {@code fromGroupId} bo'lsa — eski SG yopiladi, narx shartlari va
     * balans ({@code TRANSFER_OUT}/{@code TRANSFER_IN}) yangi SG ga ko'chadi, langar uzluksiz.
     * {@code fromGroupId} siz — oddiy qo'shish (kurs narxi, override yo'q).
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Student",
        summary = "'O''quvchi boshqa guruhga ko''chirildi'",
        entityId = "#studentId")
    public StudentDetailResponse transferGroup(Long studentId, TransferGroupRequest request) {
        if (request.getToGroupId() == null) {
            throw new BadRequestException(messages.get("student.transfer.targetRequired"));
        }

        Student student = findById(studentId);
        Group toGroup = groupRepository.findById(request.getToGroupId())
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.group.notFound", request.getToGroupId())));

        if (studentGroupRepository.existsByStudentIdAndGroupIdAndIsActiveTrue(
                studentId, request.getToGroupId())) {
            throw new BadRequestException(messages.get("student.transfer.alreadyInGroup"));
        }
        long current = studentGroupRepository.countByGroupIdAndIsActiveTrue(toGroup.getId());
        if (toGroup.getMaxStudents() != null && current >= toGroup.getMaxStudents()) {
            throw new BadRequestException(messages.get("group.full", toGroup.getMaxStudents()));
        }

        String previousStatus = student.getStatus() != null ? student.getStatus().name() : "ACTIVE";
        String reason = request.getReason() != null && !request.getReason().isBlank()
            ? request.getReason().trim() : "TRANSFERRED";
        String note = request.getNote();

        StudentStatus statusBefore = student.getStatus();
        if (request.getFromGroupId() != null) {
            EnrollmentLifecycleService.Transfer moved = enrollmentLifecycleService.transfer(studentId,
                request.getFromGroupId(), toGroup, request.getStudyFormat(), reason, note, null);
            enrollmentAudit.transfer(student, statusBefore, moved.from(), moved.from().getPaymentStartDate(),
                moved.to(), moved.moved(), request.getReason(), note);
        } else {
            LocalDate joinDate = billingStatusService.today();
            StudentGroup added = studentGroupRepository.save(StudentGroup.builder()
                .student(student)
                .group(toGroup)
                .joinDate(joinDate)
                .paymentStartDate(joinDate)
                .studyFormat(request.getStudyFormat())
                .paymentType(PaymentType.MONTHLY)
                .isTrial(false)
                .isActive(true)
                .lessonsAttended(0)
                .build());
            studentGroupRepository.flush();
            billingSnapshotService.refreshStudentFully(studentId);
            enrollmentAudit.transfer(student, statusBefore, null, null, added, null, request.getReason(), note);
        }

        StudentStatusHistory history = new StudentStatusHistory();
        history.setStudent(student);
        history.setFromStatus(previousStatus);
        // Yangi faol yozilma → ACTIVE (StudentStatusService, refresh ichida)
        history.setToStatus(student.getStatus() != null ? student.getStatus().name() : previousStatus);
        history.setReason(reason);
        history.setNotes(note != null ? note : ("Guruhga o'tkazildi: " + toGroup.getGroupName()));
        history.setChangedAt(LocalDateTime.now());
        studentStatusHistoryRepository.save(history);

        return toDetailResponse(findById(student.getId()));
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Student",
        summary = "'Yangi o''quvchi guruhga qo''shildi: ' + #result.firstName + ' ' + #result.lastName",
        entityId = "#result.id",
        label = "#result.firstName + ' ' + #result.lastName")
    public StudentResponse createAndAddStudentToGroup(Long groupId, StudentCreateAndAddRequest req) {
        Group group = groupRepository.findById(groupId)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.group.notFound", groupId)));

        long current = studentGroupRepository.countByGroupIdAndIsActiveTrue(groupId);
        if (group.getMaxStudents() != null && current >= group.getMaxStudents()) {
            throw new BadRequestException(messages.get("group.full", group.getMaxStudents()));
        }

        if (studentRepository.findByPhone(req.getPhone()).isPresent()) {
            throw new DuplicateResourceException(
                messages.get("student.phone.duplicate", req.getPhone()));
        }

        Student student = new Student();
        student.setFirstName(req.getFirstName().trim());
        student.setLastName(req.getLastName().trim());
        student.setPhone(req.getPhone().trim());
        student.setGender(req.getGender());
        student.setAdmissionNumber(generateNextAdmissionNumber());
        student.setAdmissionDate(LocalDate.now());
        student.setStatus(StudentStatus.ACTIVE);
        student.setPaymentStartDate(req.getPaymentStartDate());

        PaymentType paymentType = req.getPaymentType() != null
            ? req.getPaymentType() : PaymentType.MONTHLY;
        BigDecimal fee = req.getMonthlyFee();
        if (fee == null && group.getCourse() != null) {
            fee = group.getCourse().getMonthlyPrice();
        }
        if (fee == null) {
            fee = BigDecimal.ZERO;
        }
        if (paymentType == PaymentType.MONTHLY && (req.getMonthlyFee() == null)
                && (group.getCourse() == null || group.getCourse().getMonthlyPrice() == null)) {
            throw new BadRequestException(messages.get("student.monthlyFee.required"));
        }
        student.setMonthlyFee(fee);

        BigDecimal lessonPrice = req.getLessonPrice();
        if (lessonPrice == null && group.getCourse() != null) {
            lessonPrice = group.getCourse().getLessonPrice();
        }

        if (req.getMarketingSource() != null && !req.getMarketingSource().isBlank()) {
            try {
                student.setMarketingSource(MarketingSource.valueOf(req.getMarketingSource().toUpperCase()));
            } catch (IllegalArgumentException e) {
                student.setMarketingSource(MarketingSource.OTHER);
            }
        } else {
            student.setMarketingSource(MarketingSource.OTHER);
        }
        applySource(student, req.getSource(), req.getSourceNote(), true);

        student = studentRepository.save(student);
        applyCreatorAttribution(student, null);
        student = studentRepository.save(student);

        if (req.getParentPhone() != null && !req.getParentPhone().isBlank()) {
            syncParentFromPhone(student, req.getParentPhone(), student.getAddress());
        }

        StudentGroup sg = StudentGroup.builder()
            .student(student)
            .group(group)
            .joinDate(LocalDate.now())
            .paymentStartDate(req.getPaymentStartDate())
            .nextPaymentDate(req.getPaymentStartDate())
            .isTrial(Boolean.TRUE.equals(req.getIsTrial()))
            .isActive(true)
            // Billing v2 (§9.5): override faqat kurs narxidan farq qilsa
            .monthlyPriceOverride(EnrollmentPricing.explicitOverride(fee, group.getCourse()))
            .paymentType(paymentType)
            .lessonPrice(lessonPrice)
            .balance(BigDecimal.ZERO)
            .lessonsAttended(0)
            .build();
        studentGroupRepository.save(sg);
        studentGroupRepository.flush();

        paymentScheduleService.recalculateForStudent(student);

        student = findById(student.getId());
        enrollmentAudit.enroll(student, null, sg);
        com.crm.audit.AuditContext.summary("Yangi o'quvchi guruhga qo'shildi: "
            + EnrollmentAudit.label(student, group.getGroupName()));
        return toResponse(student);
    }

    @Transactional
    @Audited(action = AuditAction.DELETE, entity = "Student", entityId = "#id")
    public void deleteStudent(Long id) {
        Student student = findById(id);
        StudentStatus before = student.getStatus();
        AuditContext.label(student.getFirstName() + " " + student.getLastName());
        AuditContext.change("admissionNumber", null, student.getAdmissionNumber());
        AuditContext.change("phone", null, student.getPhone());
        // O'quvchi ketdi: faol yozilmalar umumiy yopish yo'li bilan, muzlatilganlari yakunlanadi —
        // holat yozilmalardan (LEFT) chiqadi, ochiq yozilma qolmaydi
        List<StudentGroup> all = studentGroupRepository.findByStudentId(id);
        for (StudentGroup sg : all) {
            if (Boolean.TRUE.equals(sg.getIsActive()) && sg.getFrozenFrom() == null && sg.getGroup() != null) {
                enrollmentLifecycleService.leave(id, sg.getGroup().getId(), "LEFT", "O'quvchi o'chirildi", null);
            } else if (sg.getFrozenFrom() != null
                    || (!Boolean.TRUE.equals(sg.getIsActive()) && "FROZEN".equals(sg.getExitReason()))) {
                enrollmentLifecycleService.closeFrozen(id, sg.getId(), "LEFT", "O'quvchi o'chirildi");
            }
        }
        if (all.isEmpty()) {
            // Hech qachon guruhga yozilmagan — qoida holatni o'zgartirmaydi, o'chirish esa LEFT
            student.setStatus(StudentStatus.LEFT);
        } else {
            studentStatusService.sync(student);
        }
        studentRepository.save(student);
        studentStatusService.recordIfChanged(student, before, "LEFT", "O'quvchi o'chirildi");
        AuditContext.change("status", before, student.getStatus());
        AuditContext.change("closedEnrollments", null, all.isEmpty() ? null : all.size());
    }

    /** Audit: o'quvchining odam o'qiydigan holati (eski → yangi solishtirish uchun). */
    private static Map<String, Object> auditState(Student s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("firstName", s.getFirstName());
        m.put("lastName", s.getLastName());
        m.put("phone", s.getPhone());
        m.put("parentPhone", s.getParentPhone());
        m.put("birthDate", s.getBirthDate());
        m.put("gender", s.getGender());
        m.put("address", s.getAddress());
        m.put("admissionNumber", s.getAdmissionNumber());
        m.put("admissionDate", s.getAdmissionDate());
        m.put("status", s.getStatus());
        m.put("source", s.getSource());
        m.put("sourceNote", s.getSourceNote());
        m.put("marketingSource", s.getMarketingSource());
        m.put("referralStudent", s.getReferralStudent() != null
            ? s.getReferralStudent().getFirstName() + " " + s.getReferralStudent().getLastName() : null);
        m.put("notes", s.getNotes());
        return m;
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "StudentGroup",
        summary = "'To''lov boshlanish sanasi o''zgartirildi'",
        entityId = "#studentId")
    public StudentDetailResponse updatePaymentStartDate(Long studentId, Long groupId,
            LocalDate paymentStartDate, Boolean isTrial) {
        // Eski qiymatlar — reanchor shu (managed) entity'ni o'zgartirishidan OLDIN
        Map<Long, EnrollmentAudit.AnchorState> before = new HashMap<>();
        for (StudentGroup open : studentGroupRepository.findActiveByStudentId(studentId)) {
            before.put(open.getId(), EnrollmentAudit.anchorState(open));
        }
        // Billing v2 (§3.6): langar o'zgarishi — ustma-ust davr bo'lsa 409 billing.anchor.overlap
        StudentGroup sg = enrollmentLifecycleService.reanchor(studentId, groupId, paymentStartDate, isTrial);
        enrollmentAudit.reanchor(findById(studentId), before.get(sg.getId()), sg);
        return getStudentById(studentId);
    }

    @Transactional(readOnly = true)
    public PageResponse<StudentResponse> searchStudents(String query, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        Page<Student> studentPage = studentRepository.searchStudents(query, pageable);
        List<StudentResponse> content = toListResponses(studentPage.getContent());
        return PageResponse.<StudentResponse>builder()
            .content(content).pageNumber(page).pageSize(size)
            .totalElements(studentPage.getTotalElements())
            .totalPages(studentPage.getTotalPages()).last(studentPage.isLast())
            .build();
    }

    @Transactional
    public StudentResponse updatePhoto(Long id, String photoUrl) {
        Student student = findById(id);
        if (photoUrl != null && !photoUrl.isBlank()) {
            student.setPhotoUrl(photoUrl.trim());
        }
        return toResponse(studentRepository.save(student));
    }

    /**
     * Ro'yxat kartalari. Bo'laklar o'zaro kesishmaydi va yig'indisi = {@code total} (har holat aynan bitta kalitda):
     * {@code active} — ACTIVE va ochiq sinov yozilmasi YO'Q; {@code trial} — ACTIVE va ochiq sinov yozilmasi bor
     * (ro'yxatda {@code status=ACTIVE&trial=true}); qolganlari holat bo'yicha. {@code trialOverdue} — {@code trial}
     * ning ichidagi (yig'indiga kirmaydi) sinov muddati o'tganlar ({@code payment_start_date < bugun}).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getStudentStats() {
        return getStudentStats(null, null);
    }

    /**
     * Holat kartalari. {@code sinceFrom}/{@code sinceTo} berilsa — barcha sonlar shu "o'quvchi bo'lgan sana" oralig'idagi
     * o'quvchilar bo'yicha (ro'yxat filtri bilan bir xil {@link StudentSince#between}); berilmasa — avvalgi so'rovlar.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getStudentStats(LocalDate sinceFrom, LocalDate sinceTo) {
        return getStudentStats(sinceFrom, sinceTo, null, null, null, null);
    }

    /**
     * Holat kartalari — ro'yxat bilan bir xil sana filtrlari ({@link StudentSince#between},
     * {@link StudentExitDates#leftBetween}, {@link StudentExitDates#frozenBetween}); birortasi berilsa barcha sonlar
     * shu o'quvchilar bo'yicha. Teskari oraliq — 400.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getStudentStats(LocalDate sinceFrom, LocalDate sinceTo,
                                               LocalDate leftFrom, LocalDate leftTo,
                                               LocalDate frozenFrom, LocalDate frozenTo) {
        validateSinceRange(sinceFrom, sinceTo);
        validateExitRanges(leftFrom, leftTo, frozenFrom, frozenTo);
        if (sinceFrom != null || sinceTo != null || leftFrom != null || leftTo != null
                || frozenFrom != null || frozenTo != null) {
            return studentStatsWithin(StudentSince.between(sinceFrom, sinceTo)
                .and(StudentExitDates.leftBetween(leftFrom, leftTo))
                .and(StudentExitDates.frozenBetween(frozenFrom, frozenTo)));
        }
        Map<StudentStatus, Long> byStatus = new java.util.EnumMap<>(StudentStatus.class);
        for (Object[] row : studentRepository.countGroupedByStatus()) {
            if (row[0] != null) {
                byStatus.put((StudentStatus) row[0], (Long) row[1]);
            }
        }
        long activeAll = byStatus.getOrDefault(StudentStatus.ACTIVE, 0L);
        long trial = studentRepository.countActiveWithOpenTrial();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", studentRepository.count());
        stats.put("active", activeAll - trial);
        stats.put("trial", trial);
        stats.put("trialOverdue", studentRepository.countActiveWithOverdueTrial(billingStatusService.today()));
        stats.put("frozen", byStatus.getOrDefault(StudentStatus.FROZEN, 0L));
        stats.put("left", byStatus.getOrDefault(StudentStatus.LEFT, 0L));
        stats.put("suspended", byStatus.getOrDefault(StudentStatus.SUSPENDED, 0L));
        stats.put("graduated", byStatus.getOrDefault(StudentStatus.GRADUATED, 0L));
        stats.put("finished", byStatus.getOrDefault(StudentStatus.FINISHED, 0L));
        stats.put("archived", byStatus.getOrDefault(StudentStatus.ARCHIVED, 0L));

        Map<String, Long> byGender = new LinkedHashMap<>();
        studentRepository.countByGender().forEach(row -> byGender.put((String) row[0], (Long) row[1]));
        stats.put("byGender", byGender);

        Map<String, Long> bySource = new LinkedHashMap<>();
        studentRepository.countByMarketingSourceGrouped()
            .forEach(row -> bySource.put(row[0].toString(), (Long) row[1]));
        stats.put("bySource", bySource);

        return stats;
    }

    /**
     * {@link #getStudentStats()} bilan bir xil kalitlar va ta'riflar, lekin faqat {@code scope} dagi o'quvchilar
     * (Criteria). "Faol" = ACTIVE − sinovda; "Sinovda" — ochiq sinov yozilmasi ({@code filterSpec(trial=true)} bilan
     * bir xil); "Sinov muddati o'tgan" — shulardan {@code payment_start_date < bugun}.
     */
    private Map<String, Object> studentStatsWithin(
            org.springframework.data.jpa.domain.Specification<Student> scope) {
        Map<StudentStatus, Long> byStatus = new java.util.EnumMap<>(StudentStatus.class);
        for (Object[] row : groupCount(scope, "status")) {
            if (row[0] != null) {
                byStatus.put((StudentStatus) row[0], ((Number) row[1]).longValue());
            }
        }
        var active = scope.and((root, q, cb) -> cb.equal(root.get("status"), StudentStatus.ACTIVE));
        long activeAll = byStatus.getOrDefault(StudentStatus.ACTIVE, 0L);
        long trial = studentRepository.count(active.and(filterSpec(null, null, null, true, null, null)));
        LocalDate today = billingStatusService.today();
        long trialOverdue = studentRepository.count(active.and((root, q, cb) -> {
            var sq = q.subquery(Long.class);
            var sg = sq.from(StudentGroup.class);
            sq.select(sg.get("id")).where(
                cb.equal(sg.get("student"), root),
                cb.isTrue(sg.get("isTrial")),
                cb.isTrue(sg.get("isActive")),
                cb.isNull(sg.get("frozenFrom")),
                cb.lessThan(sg.get("paymentStartDate"), today));
            return cb.exists(sq);
        }));

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", studentRepository.count(scope));
        stats.put("active", activeAll - trial);
        stats.put("trial", trial);
        stats.put("trialOverdue", trialOverdue);
        stats.put("frozen", byStatus.getOrDefault(StudentStatus.FROZEN, 0L));
        stats.put("left", byStatus.getOrDefault(StudentStatus.LEFT, 0L));
        stats.put("suspended", byStatus.getOrDefault(StudentStatus.SUSPENDED, 0L));
        stats.put("graduated", byStatus.getOrDefault(StudentStatus.GRADUATED, 0L));
        stats.put("finished", byStatus.getOrDefault(StudentStatus.FINISHED, 0L));
        stats.put("archived", byStatus.getOrDefault(StudentStatus.ARCHIVED, 0L));

        Map<String, Long> byGender = new LinkedHashMap<>();
        for (Object[] row : groupCount(scope.and((root, q, cb) -> cb.isNotNull(root.get("gender"))), "gender")) {
            byGender.put((String) row[0], ((Number) row[1]).longValue());
        }
        stats.put("byGender", byGender);

        Map<String, Long> bySource = new LinkedHashMap<>();
        for (Object[] row : groupCount(scope, "marketingSource")) {
            if (row[0] != null) {
                bySource.put(row[0].toString(), ((Number) row[1]).longValue());
            }
        }
        stats.put("bySource", bySource);
        return stats;
    }

    /** {@code [attribute, count]} — spec bo'yicha GROUP BY. */
    private List<Object[]> groupCount(org.springframework.data.jpa.domain.Specification<Student> spec,
                                      String attribute) {
        var cb = entityManager.getCriteriaBuilder();
        var cq = cb.createQuery(Object[].class);
        var root = cq.from(Student.class);
        cq.multiselect(root.get(attribute), cb.count(root));
        var where = spec.toPredicate(root, cq, cb);
        if (where != null) {
            cq.where(where);
        }
        cq.groupBy(root.get(attribute));
        return entityManager.createQuery(cq).getResultList();
    }

    private static void validateExitRanges(LocalDate leftFrom, LocalDate leftTo,
                                           LocalDate frozenFrom, LocalDate frozenTo) {
        StudentExitDates.validateRange(leftFrom, leftTo, "leftFrom", "leftTo");
        StudentExitDates.validateRange(frozenFrom, frozenTo, "frozenFrom", "frozenTo");
    }

    private static void validateSinceRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) {
            throw new BadRequestException("sinceTo sinceFrom dan oldin bo'lishi mumkin emas");
        }
    }

    @Transactional(readOnly = true)
    public byte[] exportStudentsCsv() {
        List<Student> students = studentRepository.findAll(Sort.by("createdAt").descending());
        StringBuilder csv = new StringBuilder();
        csv.append("ID,UUID,First Name,Last Name,Phone,Admission Number,Gender,Status,Marketing Source,Created At\n");
        for (Student s : students) {
            csv.append(s.getId()).append(",")
               .append(s.getUuid()).append(",")
               .append(esc(s.getFirstName())).append(",")
               .append(esc(s.getLastName())).append(",")
               .append(esc(s.getPhone())).append(",")
               .append(esc(s.getAdmissionNumber())).append(",")
               .append(esc(s.getGender())).append(",")
               .append(s.getStatus()).append(",")
               .append(s.getMarketingSource()).append(",")
               .append(s.getCreatedAt()).append("\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    public Student findById(Long id) {
        return studentRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(
                messages.get("error.student.notFound", id)));
    }

    private Student buildFromRequest(Student s, StudentRequest req, boolean isCreate) {
        s.setFirstName(req.getFirstName());
        s.setLastName(req.getLastName());
        s.setPhone(req.getPhone());
        s.setParentPhone(req.getParentPhone());
        s.setBirthDate(req.getBirthDate());
        s.setGender(req.getGender());
        
        if (req.getMarketingSource() != null && !req.getMarketingSource().isBlank()) {
            try {
                s.setMarketingSource(MarketingSource.valueOf(req.getMarketingSource().toUpperCase()));
            } catch (IllegalArgumentException e) {
                s.setMarketingSource(MarketingSource.OTHER);
            }
        }
        
        applySource(s, req.getSource(), req.getSourceNote(), isCreate);

        if (req.getStatus() != null && !req.getStatus().isBlank()) {
            try {
                s.setStatus(StudentStatus.valueOf(req.getStatus().toUpperCase()));
            } catch (IllegalArgumentException e) {
                s.setStatus(StudentStatus.ACTIVE);
            }
        }
        
        s.setNotes(req.getNotes());
        s.setAddress(req.getAddress());
        if (isCreate || (req.getPhotoUrl() != null && !req.getPhotoUrl().isBlank())) {
            s.setPhotoUrl(req.getPhotoUrl());
        }
        if (isCreate || (req.getAdmissionNumber() != null && !req.getAdmissionNumber().isBlank())) {
            s.setAdmissionNumber(req.getAdmissionNumber());
        }
        if (req.getAdmissionDate() != null) {
            s.setAdmissionDate(req.getAdmissionDate());
        }
        return s;
    }

    /**
     * Ro'yxat filtri {@code source} bilan: qidiruv ({@code searchStudents} dagi maydonlar), holat,
     * manba va o'qituvchi doirasi ({@code findDistinctActiveByTeacherId} — faol yozilmasi bor) birga.
     */
    private static org.springframework.data.jpa.domain.Specification<Student> filterSpec(
            String search, StudentStatus status, String source, Boolean trial, Long teacherId, Long lastTeacherId) {
        return (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> and = new ArrayList<>();
            if (trial != null) {
                var tq = query.subquery(Long.class);
                var tsg = tq.from(StudentGroup.class);
                tq.select(tsg.get("id")).where(
                    cb.equal(tsg.get("student"), root),
                    cb.isTrue(tsg.get("isTrial")),
                    cb.isTrue(tsg.get("isActive")),
                    cb.isNull(tsg.get("frozenFrom")));
                and.add(trial ? cb.exists(tq) : cb.not(cb.exists(tq)));
            }
            List<String> codes = source == null || source.isBlank() ? List.of() : Arrays.stream(source.split(","))
                .map(SourceCatalog::normalize)
                .filter(Objects::nonNull)
                .toList();
            List<String> known = codes.stream().filter(c -> !SourceCatalog.UNKNOWN.equals(c)).toList();
            List<jakarta.persistence.criteria.Predicate> or = new ArrayList<>();
            if (!known.isEmpty()) {
                or.add(cb.upper(root.get("source")).in(known));
            }
            if (codes.contains(SourceCatalog.UNKNOWN)) {
                or.add(cb.or(cb.isNull(root.get("source")), cb.equal(cb.trim(root.get("source")), "")));
            }
            if (!or.isEmpty()) {
                and.add(cb.or(or.toArray(new jakarta.persistence.criteria.Predicate[0])));
            }
            if (status != null) {
                and.add(cb.equal(root.get("status"), status));
            }
            if (search != null && !search.isBlank()) {
                String term = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                and.add(cb.or(
                    cb.like(cb.lower(root.get("firstName")), term),
                    cb.like(cb.lower(root.get("lastName")), term),
                    cb.like(root.get("phone"), "%" + search.trim() + "%"),
                    cb.like(cb.lower(cb.coalesce(root.<String>get("admissionNumber"), "")), term)));
            }
            if (teacherId != null) {
                var sq = query.subquery(Long.class);
                var sg = sq.from(StudentGroup.class);
                sq.select(sg.get("id")).where(
                    cb.equal(sg.get("student"), root),
                    cb.equal(sg.get("group").get("teacher").get("id"), teacherId),
                    cb.isTrue(sg.get("isActive")),
                    cb.isNull(sg.get("leaveDate")));
                and.add(cb.exists(sq));
            }
            if (lastTeacherId != null) {
                // Joriy (ochiq) yozilma yo'q
                var oq = query.subquery(Long.class);
                var open = oq.from(StudentGroup.class);
                oq.select(open.get("id")).where(
                    cb.equal(open.get("student"), root),
                    cb.isTrue(open.get("isActive")),
                    cb.isNull(open.get("leaveDate")));
                and.add(cb.not(cb.exists(oq)));
                // Oxirgi yopilgan yozilma (leave_date ?? exit_date, keyin id) shu o'qituvchining guruhida
                var lq = query.subquery(Long.class);
                var last = lq.from(StudentGroup.class);
                var lq2 = query.subquery(Long.class);
                var later = lq2.from(StudentGroup.class);
                var lastKey = closedKey(cb, last);
                var laterKey = closedKey(cb, later);
                lq2.select(later.get("id")).where(
                    cb.equal(later.get("student"), root),
                    closed(cb, later),
                    cb.or(cb.greaterThan(laterKey, lastKey),
                        cb.and(cb.equal(laterKey, lastKey), cb.greaterThan(later.get("id"), last.<Long>get("id")))));
                lq.select(last.get("id")).where(
                    cb.equal(last.get("student"), root),
                    closed(cb, last),
                    cb.equal(last.get("group").get("teacher").get("id"), lastTeacherId),
                    cb.not(cb.exists(lq2)));
                and.add(cb.exists(lq));
            }
            return cb.and(and.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }

    private static final LocalDate NO_CLOSE_DATE = LocalDate.of(1900, 1, 1);

    private static jakarta.persistence.criteria.Predicate closed(
            jakarta.persistence.criteria.CriteriaBuilder cb, jakarta.persistence.criteria.Root<StudentGroup> sg) {
        return cb.or(cb.isFalse(sg.get("isActive")), cb.isNull(sg.get("isActive")));
    }

    /** {@link StudentRosterService#lastEnrollment} tartibi: {@code leave_date ?? exit_date}, sanasiz — eng boshida. */
    private static jakarta.persistence.criteria.Expression<LocalDate> closedKey(
            jakarta.persistence.criteria.CriteriaBuilder cb, jakarta.persistence.criteria.Root<StudentGroup> sg) {
        jakarta.persistence.criteria.CriteriaBuilder.Coalesce<LocalDate> c = cb.coalesce();
        c.value(sg.<LocalDate>get("leaveDate"));
        c.value(sg.<LocalDate>get("exitDate"));
        c.value(cb.literal(NO_CLOSE_DATE));
        return c;
    }

    /**
     * Manba (V79) — ixtiyoriy. Yaratishda bo'sh bo'lsa null; tahrirda {@code null} — o'zgarmaydi,
     * bo'sh satr — tozalaydi. Qiymat {@link SourceCatalog#STUDENT_SOURCES} dan bo'lishi shart
     * (400 {@code student.source.invalid}); lid konvertatsiyasi bu tekshiruvdan o'tmaydi.
     */
    private void applySource(Student s, String rawSource, String rawNote, boolean isCreate) {
        if (isCreate || rawSource != null) {
            String source = SourceCatalog.normalize(rawSource);
            if (source != null && !SourceCatalog.isStudentSource(source)) {
                throw CodedException.badRequest("student.source.invalid", rawSource);
            }
            s.setSource(source);
        }
        if (isCreate || rawNote != null) {
            s.setSourceNote(rawNote != null && !rawNote.isBlank() ? rawNote.trim() : null);
        }
    }

    private StudentResponse toResponse(Student s) {
        StudentGroup current = studentGroupRepository.findActiveByStudentId(s.getId())
            .stream()
            .max(Comparator.comparing(StudentGroup::getJoinDate,
                Comparator.nullsLast(Comparator.naturalOrder())))
            .orElse(null);
        return toResponse(s, current);
    }

    /**
     * Ro'yxat sahifasi: joriy guruh (faol yozilma) va joriy guruhi yo'qlarga oxirgi yopilgan guruh
     * ({@code lastGroup}, sana, sabab) — ikkita batch so'rov, N+1 yo'q.
     */
    private List<StudentResponse> toListResponses(List<Student> students) {
        List<Long> ids = students.stream().map(Student::getId).collect(Collectors.toList());
        Map<Long, LocalDate> since = StudentSince.load(entityManager, students);
        Map<Long, StudentGroup> currentGroups = loadCurrentGroups(ids);
        List<Long> withoutGroup = ids.stream().filter(id -> !currentGroups.containsKey(id)).toList();
        Map<Long, StudentGroup> lastGroups = studentRosterService.lastClosedEnrollments(withoutGroup);
        Map<Long, StudentExitDates.Dates> exits = StudentExitDates.load(studentGroupRepository, ids);
        List<StudentResponse> out = new ArrayList<>(students.size());
        for (Student s : students) {
            StudentResponse r = toResponse(s, currentGroups.get(s.getId()));
            r.setStudentSince(since.get(s.getId()));
            applyExitDates(r, exits.getOrDefault(s.getId(), StudentExitDates.Dates.NONE));
            StudentGroup last = lastGroups.get(s.getId());
            if (last != null && last.getGroup() != null) {
                Group g = last.getGroup();
                r.setLastGroup(StudentResponse.LastGroup.builder()
                    .id(g.getId())
                    .name(g.getGroupName())
                    .teacherId(g.getTeacher() != null ? g.getTeacher().getId() : null)
                    .teacherName(StudentRosterService.teacherName(g.getTeacher()))
                    .build());
                com.crm.entity.enums.ExitReasonCode code = StudentRosterService.exitCode(last);
                r.setExitReasonCode(code);
                r.setExitReasonLabel(code != null ? code.getLabel() : null);
            }
            out.add(r);
        }
        return out;
    }

    /** {@link StudentExitDates} natijasi javobga (leftAt, leftReason, leftGroupName, frozenAt, frozenGroupName). */
    private static void applyExitDates(StudentResponse r, StudentExitDates.Dates d) {
        r.setLeftAt(d.leftAt());
        if (d.left() != null) {
            com.crm.entity.enums.ExitReasonCode code = d.leftReasonCode();
            r.setLeftReason(code != null
                ? StudentResponse.LeftReason.builder().code(code).label(code.getLabel()).build() : null);
            r.setLeftGroupName(d.left().getGroup() != null ? d.left().getGroup().getGroupName() : null);
        }
        r.setFrozenAt(d.frozenAt());
        if (d.frozen() != null) {
            r.setFrozenGroupName(d.frozen().getGroup() != null ? d.frozen().getGroup().getGroupName() : null);
        }
    }

    private StudentResponse toResponse(Student s, StudentGroup currentGroup) {
        StudentResponse.StudentResponseBuilder builder = StudentResponse.builder()
            .id(s.getId()).uuid(s.getUuid())
            .firstName(s.getFirstName()).lastName(s.getLastName())
            .phone(s.getPhone()).parentPhone(s.getParentPhone())
            .birthDate(s.getBirthDate()).gender(s.getGender())
            .marketingSource(s.getMarketingSource())
            .source(s.getSource()).sourceNote(s.getSourceNote())
            .status(s.getStatus()).notes(s.getNotes())
            .address(s.getAddress()).photoUrl(s.getPhotoUrl())
            .admissionNumber(s.getAdmissionNumber()).admissionDate(s.getAdmissionDate())
            .referralStudentId(s.getReferralStudent() != null ? s.getReferralStudent().getId() : null)
            .paymentStatus(s.getPaymentStatus() != null ? s.getPaymentStatus() : PaymentStatus.PENDING)
            .paymentStartDate(s.getPaymentStartDate())
            .nextPaymentDate(s.getNextPaymentDate())
            .monthlyFee(s.getMonthlyFee())
            .balance(s.getBalance() != null ? s.getBalance() : BigDecimal.ZERO)
            .debt(s.getDebt() != null ? s.getDebt() : BigDecimal.ZERO)
            .nextPaymentAmount(s.getNextPaymentAmount())
            .createdAt(s.getCreatedAt());

        if (currentGroup != null && currentGroup.getGroup() != null) {
            builder.currentGroupId(currentGroup.getGroup().getId())
                .currentGroupName(currentGroup.getGroup().getGroupName())
                .studyFormat(currentGroup.getStudyFormat());
        }
        return builder.build();
    }

    private Map<Long, StudentGroup> loadCurrentGroups(Collection<Long> studentIds) {
        if (studentIds == null || studentIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, StudentGroup> map = new LinkedHashMap<>();
        for (StudentGroup sg : studentGroupRepository.findActiveByStudentIds(studentIds)) {
            Long sid = sg.getStudent() != null ? sg.getStudent().getId() : null;
            if (sid == null) {
                continue;
            }
            // Query ordered by joinDate DESC — keep first (latest) per student
            map.putIfAbsent(sid, sg);
        }
        return map;
    }

    /**
     * {@code studyFormat} null bo'lsa yozuvda ham null qoladi — format
     * majburiy emas va ortga qarab to'ldirilmaydi.
     */
    private void addStudentToGroupIfNeeded(Student student, Long groupId, StudyFormat studyFormat) {
        Group group = groupRepository.findById(groupId).orElse(null);
        if (group == null) {
            return;
        }
        if (studentGroupRepository.findByStudentIdAndGroupIdAndIsActiveTrue(student.getId(), groupId)
            .isPresent()) {
            return;
        }
        long current = studentGroupRepository.countByGroupIdAndIsActiveTrue(groupId);
        if (group.getMaxStudents() != null && current >= group.getMaxStudents()) {
            throw new BadRequestException(messages.get("group.full", group.getMaxStudents()));
        }
        LocalDate joinDate = LocalDate.now();
        BigDecimal fee = group.getCourse() != null && group.getCourse().getMonthlyPrice() != null
            ? group.getCourse().getMonthlyPrice() : BigDecimal.ZERO;
        student.setPaymentStartDate(joinDate);
        student.setMonthlyFee(fee);
        studentRepository.save(student);

        StudentGroup sg = StudentGroup.builder()
            .student(student)
            .group(group)
            .joinDate(joinDate)
            .paymentStartDate(joinDate)
            .nextPaymentDate(joinDate)
            .studyFormat(studyFormat)
            .isTrial(false)
            .isActive(true)
            .lessonsAttended(0)
            .build();
        studentGroupRepository.save(sg);
        studentGroupRepository.flush();
        paymentScheduleService.recalculateForStudent(student);
    }

    private StudentDetailResponse toDetailResponse(Student s) {
        List<StudentDetailResponse.GroupSummary> activeGroups = studentGroupRepository
            .findActiveByStudentId(s.getId()).stream()
            .map(this::toGroupSummary)
            .collect(Collectors.toList());

        StudentGroup current = studentGroupRepository.findActiveByStudentId(s.getId())
            .stream()
            .max(Comparator.comparing(StudentGroup::getJoinDate,
                Comparator.nullsLast(Comparator.naturalOrder())))
            .orElse(null);

        List<StudentDetailResponse.StudentParentInfo> parents = studentParentRepository
            .findByStudentId(s.getId()).stream()
            .map(sp -> StudentDetailResponse.StudentParentInfo.builder()
                .parentId(sp.getParent().getId())
                .fullName(sp.getParent().getFullName())
                .phone(sp.getParent().getPhone())
                .address(sp.getParent().getAddress())
                .relation(sp.getRelation())
                .isPrimary(sp.getIsPrimary())
                .build())
            .collect(Collectors.toList());

        List<StudentDetailResponse.PaymentSummary> paymentHistory = paymentRepository
            .findByStudent_IdOrderByCreatedAtDesc(s.getId()).stream()
            .limit(20)
            .map(this::toPaymentSummary)
            .collect(Collectors.toList());

        Map<String, Integer> attendanceSummary = new LinkedHashMap<>();
        attendanceSummary.put("present", 0);
        attendanceSummary.put("absent", 0);
        attendanceSummary.put("late", 0);
        for (Object[] row : attendanceRepository.countByStudentGrouped(s.getId())) {
            AttendanceStatus st = (AttendanceStatus) row[0];
            int c = ((Number) row[1]).intValue();
            if (st != null) {
                attendanceSummary.put(st.name().toLowerCase(Locale.ROOT), c);
            }
        }

        StudentDetailResponse.StudentDetailResponseBuilder builder = StudentDetailResponse.builder()
            .id(s.getId()).uuid(s.getUuid())
            .firstName(s.getFirstName()).lastName(s.getLastName())
            .phone(s.getPhone()).parentPhone(s.getParentPhone())
            .birthDate(s.getBirthDate()).gender(s.getGender())
            .marketingSource(s.getMarketingSource())
            .source(s.getSource()).sourceNote(s.getSourceNote())
            .status(s.getStatus()).notes(s.getNotes())
            .address(s.getAddress()).photoUrl(s.getPhotoUrl())
            .admissionNumber(s.getAdmissionNumber()).admissionDate(s.getAdmissionDate())
            .referralStudentId(s.getReferralStudent() != null ? s.getReferralStudent().getId() : null)
            .paymentStatus(s.getPaymentStatus() != null ? s.getPaymentStatus() : PaymentStatus.PENDING)
            .paymentStartDate(s.getPaymentStartDate())
            .nextPaymentDate(s.getNextPaymentDate())
            .monthlyFee(s.getMonthlyFee())
            .balance(s.getBalance() != null ? s.getBalance() : BigDecimal.ZERO)
            .debt(s.getDebt() != null ? s.getDebt() : BigDecimal.ZERO)
            .nextPaymentAmount(s.getNextPaymentAmount())
            .activeGroups(activeGroups)
            .paymentHistory(paymentHistory)
            .attendanceSummary(attendanceSummary)
            .parents(parents)
            .createdAt(s.getCreatedAt())
            .trialOverdue(studentGroupRepository.findActiveByStudentId(s.getId()).stream()
                .anyMatch(sg -> isTrialOverdue(sg, billingStatusService.today())));

        if (current != null && current.getGroup() != null) {
            builder.currentGroupId(current.getGroup().getId())
                .currentGroupName(current.getGroup().getGroupName())
                .studyFormat(current.getStudyFormat());
        }
        return builder.build();
    }

    private StudentDetailResponse.GroupSummary toGroupSummary(StudentGroup sg) {
        Group g = sg.getGroup();
        if (g == null) {
            return StudentDetailResponse.GroupSummary.builder()
                .studyFormat(sg.getStudyFormat())
                .joinDate(sg.getJoinDate())
                .leaveDate(sg.getLeaveDate())
                .isActive(sg.getIsActive())
                .paymentStatus(sg.getPaymentStatus() != null ? sg.getPaymentStatus().name() : null)
                .monthlyPrice(sg.getMonthlyPriceOverride())
                .build();
        }
        Course course = g.getCourse();
        BigDecimal monthlyPrice = sg.getMonthlyPriceOverride() != null
            ? sg.getMonthlyPriceOverride()
            : (course != null ? course.getMonthlyPrice() : null);
        return StudentDetailResponse.GroupSummary.builder()
            .studyFormat(sg.getStudyFormat())
            .groupId(g.getId())
            .groupName(g.getGroupName())
            .courseName(course != null ? course.getCourseName() : null)
            .teacherName(g.getTeacher() != null
                ? g.getTeacher().getFirstName() + " " + g.getTeacher().getLastName() : null)
            .paymentStatus(sg.getPaymentStatus() != null ? sg.getPaymentStatus().name() : null)
            .joinDate(sg.getJoinDate())
            .leaveDate(sg.getLeaveDate())
            .isActive(sg.getIsActive())
            .monthlyPrice(monthlyPrice)
            // Billing v2 — snapshot (§8): har SG alohida qator
            .studentGroupId(sg.getId())
            .paymentType(sg.getPaymentType() != null ? sg.getPaymentType().name() : null)
            .balance(sg.getBalance() != null ? sg.getBalance() : BigDecimal.ZERO)
            .debt(sg.getBalance() != null && sg.getBalance().signum() < 0
                ? sg.getBalance().negate() : BigDecimal.ZERO)
            .debtSince(sg.getDebtSince())
            .nextPaymentDate(sg.getNextPaymentDate())
            .nextPaymentAmount(sg.getNextPaymentAmount())
            .effectiveFee(sg.getPaymentType() == PaymentType.PER_LESSON
                ? com.crm.billing.EnrollmentPricing.effectiveLessonPrice(sg)
                : com.crm.billing.EnrollmentPricing.effectiveMonthlyFee(sg))
            .discountPercentage(sg.getDiscountPercentage())
            .billingDay(sg.getPaymentStartDate() != null ? sg.getPaymentStartDate().getDayOfMonth() : null)
            .paymentStartDate(sg.getPaymentStartDate())
            .frozenFrom(sg.getFrozenFrom())
            .isTrial(sg.getIsTrial())
            .plannedEndDate(sg.getPlannedEndDate())
            .plannedEndAmount(sg.getPlannedEndAmount())
            .plannedEndComment(sg.getPlannedEndComment())
            .build();
    }

    private StudentDetailResponse.PaymentSummary toPaymentSummary(Payment p) {
        return StudentDetailResponse.PaymentSummary.builder()
            .id(p.getId())
            .receiptNumber(p.getReceiptNumber())
            .amount(p.getAmount())
            .formattedAmount(formatUzs(p.getAmount()))
            .paymentDate(p.getPaymentDate())
            .paymentMethod(p.getPaymentMethod())
            .groupName(p.getGroup() != null ? p.getGroup().getGroupName() : null)
            .status(p.getStatus())
            .build();
    }

    private static String formatUzs(BigDecimal amount) {
        if (amount == null) {
            return "0 so'm";
        }
        long v = amount.setScale(0, RoundingMode.HALF_UP).longValue();
        return String.format(Locale.US, "%,d", v).replace(',', ' ') + " so'm";
    }

    private String esc(String val) {
        if (val == null) return "";
        return "\"" + val.replace("\"", "\"\"") + "\"";
    }

    /**
     * Ochiq sinov yozilmalari. {@code trialOverdue} — sinov muddati o'tgan ({@code payment_start_date < bugun}); ular
     * ro'yxat tepasida (eng eskisi birinchi), qolganlari {@code payment_start_date} bo'yicha.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getTrialStudents() {
        LocalDate today = billingStatusService.today();
        return studentGroupRepository
            .findActiveTrials()
            .stream()
            .filter(sg -> sg.getFrozenFrom() == null)
            .sorted(java.util.Comparator
                .comparing((StudentGroup sg) -> !isTrialOverdue(sg, today))
                .thenComparing(StudentGroup::getPaymentStartDate,
                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                .thenComparing(StudentGroup::getId))
            .map(sg -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("studentId", sg.getStudent().getId());
                m.put("studentName",
                    sg.getStudent().getFirstName() + " " +
                    sg.getStudent().getLastName());
                m.put("phone", sg.getStudent().getPhone());
                m.put("groupId", sg.getGroup().getId());
                m.put("groupName", sg.getGroup().getGroupName());
                m.put("joinDate", sg.getJoinDate());
                m.put("lessonsAttended", sg.getLessonsAttended());
                m.put("studentGroupId", sg.getId());
                m.put("paymentStartDate", sg.getPaymentStartDate());
                m.put("trialOverdue", isTrialOverdue(sg, today));
                return m;
            })
            .collect(Collectors.toList());
    }

    /** Ochiq (faol, muzlatilmagan) sinov yozilmasi va {@code payment_start_date < today}. */
    static boolean isTrialOverdue(StudentGroup sg, LocalDate today) {
        return Boolean.TRUE.equals(sg.getIsTrial()) && Boolean.TRUE.equals(sg.getIsActive())
            && sg.getFrozenFrom() == null && sg.getPaymentStartDate() != null
            && sg.getPaymentStartDate().isBefore(today);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getStudentHistory(Long studentId) {
        findById(studentId);
        return studentStatusHistoryRepository
            .findByStudent_IdOrderByChangedAtDesc(studentId)
            .stream()
            .map(h -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", h.getId());
                m.put("fromStatus", h.getFromStatus());
                m.put("toStatus", h.getToStatus());
                m.put("reason", h.getReason());
                m.put("notes", h.getNotes());
                m.put("changedAt", h.getChangedAt());
                return m;
            })
            .collect(Collectors.toList());
    }

    /** Billing v2 (§6.7): preview va freeze bitta {@code FreezePlan} dan. */
    @Transactional(readOnly = true)
    public FreezeStudentResponse previewFreeze(Long studentId, FreezeStudentRequest request) {
        FreezeStudentRequest r = request != null ? request : new FreezeStudentRequest();
        return enrollmentLifecycleService.previewFreeze(studentId, r.getGroupId(), r.getFreezeDate(), r.getFrozenFrom());
    }

    /**
     * Billing v2 (§6.7): faqat tanlangan yozilma muzlatiladi, MONTHLY da proporsional
     * {@code PERIOD_REFUND}. O'quvchi FROZEN — faqat barcha faol guruhlari muzlatilganda.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Student",
        summary = "'O''quvchi muzlatildi'",
        entityId = "#studentId")
    public FreezeStudentResponse freezeStudent(Long studentId, FreezeStudentRequest request) {
        FreezeStudentRequest r = request != null ? request : new FreezeStudentRequest();
        StudentStatus statusBefore = studentRepository.findById(studentId).map(Student::getStatus).orElse(null);
        FreezeStudentResponse result = enrollmentLifecycleService.freeze(studentId, r.getGroupId(), r.getFreezeDate(),
            r.getFrozenFrom(), r.getReason(), r.getNote());
        enrollmentAudit.freeze(findById(studentId), statusBefore, result, r.getReason(), r.getNote());
        return result;
    }

    /** Muzlatish sanasini o'zgartirish — dry-run (hech narsa yozmaydi). */
    @Transactional(readOnly = true)
    public com.crm.dto.response.FreezeDateDtos.Result previewFreezeDateChange(Long studentId,
            com.crm.dto.request.FreezeDateChangeRequest request) {
        com.crm.dto.request.FreezeDateChangeRequest r = request != null ? request
            : new com.crm.dto.request.FreezeDateChangeRequest();
        return freezeDateResult(enrollmentLifecycleService.previewFreezeDateChange(studentId, r.getStudentGroupId(),
            r.getGroupId(), r.getFrozenFrom()), false);
    }

    /**
     * Allaqachon muzlatilgan yozilmaning muzlatish sanasi (SA/ADMIN, izoh majburiy): eski qaytarim REVERSAL bilan bekor
     * qilinadi, yangi sana bilan PERIOD_REFUND yoziladi; audit — eski → yangi sana, qaytarim farqi, balans.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Student",
        summary = "'Muzlatish sanasi o''zgartirildi'",
        entityId = "#studentId")
    public com.crm.dto.response.FreezeDateDtos.Result changeFreezeDate(Long studentId,
            com.crm.dto.request.FreezeDateChangeRequest request) {
        com.crm.dto.request.FreezeDateChangeRequest r = request != null ? request
            : new com.crm.dto.request.FreezeDateChangeRequest();
        com.crm.billing.EnrollmentLifecycleService.FreezeDatePlan plan = enrollmentLifecycleService.changeFreezeDate(
            studentId, r.getStudentGroupId(), r.getGroupId(), r.getFrozenFrom(), r.getNote());
        com.crm.dto.response.FreezeDateDtos.Result result = freezeDateResult(plan, true);
        enrollmentAudit.freezeDateChange(findById(studentId), result, r.getNote());
        return result;
    }

    private static com.crm.dto.response.FreezeDateDtos.Result freezeDateResult(
            com.crm.billing.EnrollmentLifecycleService.FreezeDatePlan plan, boolean applied) {
        StudentGroup sg = plan.enrollment();
        List<com.crm.dto.response.FreezeDateDtos.Line> lines = plan.lines().stream()
            .map(l -> new com.crm.dto.response.FreezeDateDtos.Line(l.period().getId(), l.period().getPeriodStart(),
                l.period().getPeriodEnd(), com.crm.billing.Money.normalize(com.crm.billing.Money.nz(l.period().getAmount())),
                l.period().carried(), com.crm.billing.Money.normalize(l.oldRefund()),
                com.crm.billing.Money.normalize(l.newRefund()),
                com.crm.billing.Money.normalize(l.newRefund().subtract(l.oldRefund()))))
            .toList();
        BigDecimal diff = plan.newTotal().subtract(plan.oldTotal());
        return new com.crm.dto.response.FreezeDateDtos.Result(applied,
            sg.getStudent() != null ? sg.getStudent().getId() : null, sg.getId(),
            sg.getGroup() != null ? sg.getGroup().getId() : null,
            sg.getGroup() != null ? sg.getGroup().getGroupName() : null,
            sg.getPaymentType() != null ? sg.getPaymentType().name() : null, plan.oldDate(), plan.newDate(), lines,
            com.crm.billing.Money.normalize(plan.oldTotal()), com.crm.billing.Money.normalize(plan.newTotal()),
            com.crm.billing.Money.normalize(diff), com.crm.billing.Money.normalize(plan.balanceBefore()),
            com.crm.billing.Money.normalize(plan.after().balance()), com.crm.billing.Money.normalize(plan.after().debt()),
            plan.after().status() != null ? plan.after().status().name() : null);
    }

    /**
     * Billing v2 (§6.7): o'sha SG qayta faollashadi — yangi SG yaratilmaydi, balans
     * ko'chirilmaydi; yangi langardan accrual.
     */
    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Student",
        summary = "'O''quvchi muzlatishdan chiqarildi'",
        entityId = "#studentId")
    public StudentDetailResponse unfreezeStudent(Long studentId, UnfreezeStudentRequest request) {
        Student student = findById(studentId);
        StudentStatus statusBefore = student.getStatus();
        EnrollmentAudit.FrozenState was = enrollmentAudit.captureFrozen(
            studentGroupRepository.findByStudentId(studentId), request.getGroupId());
        StudentGroup sg = enrollmentLifecycleService.unfreeze(studentId, request.getGroupId(),
            request.getPaymentStartDate());
        enrollmentAudit.unfreeze(student, statusBefore, was, sg);
        return getStudentById(studentId);
    }

    @Transactional(readOnly = true)
    public List<BalanceHistoryItemDto> getBalanceHistory(
            Long studentId, Long groupId, LocalDate from, LocalDate to) {
        return balanceTransactionService.getHistory(studentId, groupId, from, to);
    }

    @Transactional
    public BalanceHistoryItemDto adjustBalance(Long studentId, BalanceAdjustRequest request) {
        return balanceTransactionService.manualAdjust(
            studentId, request.getGroupId(), request.getAmount(), request.getNote(), request.getEffectiveDate());
    }

    /** Billing v2 (§13 #6): SA qo'lda guruhlar orasida balans ko'chiradi. */
    @Transactional
    public List<BalanceHistoryItemDto> transferBalance(Long studentId, BalanceTransferRequest request) {
        return balanceTransactionService.transferBetweenGroups(studentId, request.getFromGroupId(),
            request.getToGroupId(), request.getAmount(), request.getNote());
    }

    /**
     * createdBy = joriy user; attributedUserId = attributedOverride ?? createdBy.
     * Eski yozuvlar NULL qoladi (repair qilinmaydi).
     */
    public void applyCreatorAttribution(Student student, User attributedOverride) {
        if (student == null) {
            return;
        }
        User creator = null;
        try {
            creator = teacherAccessService.getCurrentUserOrThrow();
        } catch (Exception ignored) {
            // background / no auth
        }
        if (creator != null) {
            student.setCreatedBy(creator);
        }
        if (attributedOverride != null) {
            student.setAttributedUserId(attributedOverride.getId());
        } else if (creator != null) {
            student.setAttributedUserId(creator.getId());
        }
    }
}
