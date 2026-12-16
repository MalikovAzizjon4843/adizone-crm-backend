package com.crm.service;

import com.crm.audit.AuditAction;
import com.crm.audit.AuditContext;
import com.crm.audit.AuditDiff;
import com.crm.audit.Audited;
import com.crm.billing.GroupEndDateService;
import com.crm.dto.response.GroupEndDateDtos;
import com.crm.config.Messages;
import com.crm.dto.request.GroupRequest;
import com.crm.dto.request.StudentGroupRequest;
import com.crm.dto.response.GroupLessonDaysResponse;
import com.crm.dto.response.GroupResponse;
import com.crm.dto.response.ScheduleResponse;
import com.crm.dto.response.SuspendedStudentResponse;
import com.crm.entity.Course;
import com.crm.entity.Group;
import com.crm.entity.GroupScheduleDay;
import com.crm.entity.Student;
import com.crm.entity.StudentGroup;
import com.crm.entity.StudentStatusHistory;
import com.crm.entity.Teacher;
import com.crm.entity.Timetable;
import com.crm.entity.Classroom;
import com.crm.entity.enums.GroupStatus;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.PaymentType;
import com.crm.exception.BadRequestException;
import com.crm.exception.ResourceNotFoundException;
import com.crm.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class GroupService {

    private final GroupRepository groupRepository;
    private final CourseService courseService;
    private final TeacherRepository teacherRepository;
    private final StudentRepository studentRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final GroupScheduleDayRepository groupScheduleDayRepository;
    private final GroupScheduleService groupScheduleService;
    private final ClassroomRepository classroomRepository;
    private final TimetableRepository timetableRepository;
    private final StudentStatusHistoryRepository studentStatusHistoryRepository;
    private final PaymentScheduleService paymentScheduleService;
    private final TeacherAccessService teacherAccessService;
    private final Messages messages;
    private final com.crm.billing.BillingStatusService billingStatusService;
    private final com.crm.billing.EnrollmentLifecycleService enrollmentLifecycleService;
    private final com.crm.billing.StudentStatusService studentStatusService;
    private final GroupEndDateService groupEndDateService;
    private final com.crm.repository.StudyLevelRepository studyLevelRepository;
    private final com.crm.billing.TransferAdvisor transferAdvisor;
    private final EnrollmentAudit enrollmentAudit;

    @Transactional(readOnly = true)
    public List<GroupResponse> getAllGroups(GroupStatus status) {
        List<Group> groups;
        var teacherScope = teacherAccessService.resolveTeacherScope();
        if (teacherScope.isPresent()) {
            Long teacherId = teacherScope.get().getId();
            groups = status != null
                ? groupRepository.findByTeacher_IdAndStatus(teacherId, status)
                : groupRepository.findByTeacherId(teacherId);
        } else {
            groups = status != null
                ? groupRepository.findByStatus(status)
                : groupRepository.findAll();
        }
        if (groups.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Long, Integer> activeCounts = loadActiveStudentCountsByGroup();
        // Jadval kunlari — barcha guruhlar uchun bitta so'rov (N+1 emas), xona bilan.
        Map<Long, List<GroupScheduleDay>> daysByGroup = groupScheduleDayRepository
            .findWithRoomByGroupIds(groups.stream().map(Group::getId).collect(Collectors.toList()))
            .stream()
            .collect(Collectors.groupingBy(d -> d.getGroup().getId()));
        return groups.stream()
            .map(g -> toResponse(g, false, activeCounts.getOrDefault(g.getId(), 0),
                daysByGroup.getOrDefault(g.getId(), List.of())))
            .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public GroupResponse getGroupById(Long id) {
        Group group = findById(id);
        teacherAccessService.assertOwnsGroup(group);
        return toResponse(group, true, null);
    }

    @Transactional(readOnly = true)
    public List<GroupResponse.ScheduleDayResponse> getSchedule(Long groupId) {
        Group group = findById(groupId);
        teacherAccessService.assertOwnsGroup(group);
        return mapScheduleDays(groupId);
    }

    @Transactional(readOnly = true)
    public GroupLessonDaysResponse getLessonDays(Long groupId) {
        Group group = findById(groupId);
        teacherAccessService.assertOwnsGroup(group);

        // Yagona manba: davomat (mark, missing) ham aynan shu kunlardan foydalanadi.
        List<GroupLessonDaysResponse.LessonDayItem> days = groupScheduleService.lessonSlots(groupId).stream()
            .map(slot -> GroupLessonDaysResponse.LessonDayItem.builder()
                .dayOfWeek(slot.dayOfWeek())
                .startTime(slot.startTime())
                .endTime(slot.endTime())
                .roomName(resolveRoomName(slot.room(), group))
                .build())
            .collect(Collectors.toList());

        return GroupLessonDaysResponse.builder()
            .groupId(group.getId())
            .groupName(group.getGroupName())
            .days(days)
            .build();
    }

    private void warnIfNoLessonDays(Group group) {
        if (group == null || group.getId() == null) {
            return;
        }
        if (groupScheduleService.lessonSlots(group.getId()).isEmpty()) {
            log.warn("Guruhda dars kunlari belgilanmagan — davomat kiritib bo'lmaydi (groupId={}, name={})",
                group.getId(), group.getGroupName());
        }
    }

    private static String resolveRoomName(Classroom room, Group group) {
        if (room != null) {
            if (room.getRoomNumber() != null && !room.getRoomNumber().isBlank()) {
                return room.getRoomNumber();
            }
            if (room.getRoomName() != null && !room.getRoomName().isBlank()) {
                return room.getRoomName();
            }
        }
        if (group != null && group.getClassroom() != null) {
            Classroom c = group.getClassroom();
            if (c.getRoomNumber() != null && !c.getRoomNumber().isBlank()) {
                return c.getRoomNumber();
            }
            return c.getRoomName();
        }
        return group != null ? group.getRoom() : null;
    }

    @Transactional(readOnly = true)
    public List<SuspendedStudentResponse> getSuspendedStudents(Long groupId) {
        Group group = findById(groupId);
        teacherAccessService.assertOwnsGroup(group);
        // Billing v2: SUSPENDED holati yo'q — guruhning OVERDUE (muddati o'tgan qarzli) SG lari (§4.5)
        LocalDate today = billingStatusService.today();
        // Muzlatilgan yozilma — qarzdorlar hisobida emas (DebtorService.inScope, yagona qoida); yopilganlar — avvalgidek
        return studentGroupRepository.findWithDebtByGroupId(groupId).stream()
            .filter(sg -> com.crm.billing.DebtorService.inScope(sg, com.crm.billing.DebtorService.Scope.ALL, false))
            .filter(sg -> billingStatusService.isOverdue(sg, today))
            .map(sg -> SuspendedStudentResponse.builder()
                .studentId(sg.getStudent().getId())
                .studentName(sg.getStudent().getFirstName() + " " + sg.getStudent().getLastName())
                .groupId(groupId)
                .groupName(group.getGroupName())
                .suspendedAt(sg.getDebtSince() != null ? sg.getDebtSince().atStartOfDay() : null)
                .suspensionReason("OVERDUE")
                .daysSinceSuspended(sg.getDebtSince() != null
                    ? ChronoUnit.DAYS.between(sg.getDebtSince(), today) : null)
                .build())
            .collect(Collectors.toList());
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "Group",
        summary = "'Yangi guruh yaratildi: ' + #result.groupName",
        entityId = "#result.id", label = "#result.groupName")
    public GroupResponse createGroup(GroupRequest request) {
        Course course = courseService.findById(request.getCourseId());
        GroupStatus status = isBlank(request.getStatus()) ? GroupStatus.ACTIVE : parseStatus(request.getStatus());
        groupEndDateService.validateDates(request.getStartDate(), request.getEndDate(), status);

        Group group = Group.builder()
            .groupName(request.getGroupName())
            .course(course)
            .room(request.getRoom())
            .maxStudents(request.getMaxStudents())
            .startDate(request.getStartDate())
            .endDate(request.getEndDate())
            .status(status)
            .lessonType(isBlank(request.getLessonType())
                ? (course.getLessonType() != null ? course.getLessonType() : com.crm.entity.enums.LessonType.GROUP)
                : parseLessonType(request.getLessonType()))
            .levelId(request.getLevelId() != null ? levelOrNull(request.getLevelId()) : course.getLevelId())
            .notes(request.getNotes())
            .build();

        if (request.getTeacherId() != null) {
            Teacher teacher = teacherRepository.findById(request.getTeacherId())
                .orElseThrow(() -> new ResourceNotFoundException("Teacher", request.getTeacherId()));
            group.setTeacher(teacher);
        }
        applyClassroom(group, request.getClassroomId());

        Group saved = groupRepository.save(group);

        List<GroupRequest.ScheduleDayRequest> resolved = resolveScheduleDays(request);
        if (resolved != null) {
            saveScheduleDays(saved, resolved);
        }
        warnIfNoLessonDays(saved);
        // Audit: yangi guruh maydonlari (null → qiymat)
        AuditDiff.created(auditState(saved));
        AuditContext.change("endDate", null, saved.getEndDate());
        AuditContext.change("status", null, saved.getStatus());

        return toResponse(groupRepository.findById(saved.getId()).orElse(saved), false, null);
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Group",
        summary = "'Guruh o''zgartirildi: ' + #result.groupName",
        entityId = "#id", label = "#result.groupName")
    public GroupResponse updateGroup(Long id, GroupRequest request) {
        Group group = findById(id);
        Course course = courseService.findById(request.getCourseId());
        // Audit: eski holat (nom, kurs, o'qituvchi, xona, jadval, ...) — endDate / status afterBillingTermsChanged da
        Map<String, Object> auditBefore = auditState(group);
        LocalDate oldEndDate = group.getEndDate();
        GroupStatus oldStatus = group.getStatus();
        // Berilmasa — joriy status saqlanadi (ACTIVE ga qaytarilmaydi).
        GroupStatus newStatus = isBlank(request.getStatus()) ? oldStatus : parseStatus(request.getStatus());
        groupEndDateService.validateDates(request.getStartDate(), request.getEndDate(), newStatus);

        group.setGroupName(request.getGroupName());
        group.setCourse(course);
        group.setRoom(request.getRoom());
        group.setMaxStudents(request.getMaxStudents());
        group.setStartDate(request.getStartDate());
        group.setEndDate(request.getEndDate());
        group.setNotes(request.getNotes());
        group.setStatus(newStatus);
        // Berilmasa — joriy dars turi saqlanadi
        if (!isBlank(request.getLessonType())) {
            group.setLessonType(parseLessonType(request.getLessonType()));
        }
        // Daraja (V87): null — o'zgarmaydi, 0 — olib tashlash
        if (request.getLevelId() != null) {
            group.setLevelId(levelOrNull(request.getLevelId()));
        }

        if (request.getTeacherId() != null) {
            Teacher teacher = teacherRepository.findById(request.getTeacherId())
                .orElseThrow(() -> new ResourceNotFoundException("Teacher", request.getTeacherId()));
            group.setTeacher(teacher);
        } else {
            group.setTeacher(null);
        }
        applyClassroom(group, request.getClassroomId());

        Group saved = groupRepository.save(group);

        if (request.getScheduleDays() != null || request.getSchedules() != null) {
            List<GroupRequest.ScheduleDayRequest> resolved = resolveScheduleDays(request);
            if (resolved != null) {
                saveScheduleDays(saved, resolved);
            }
        }
        warnIfNoLessonDays(saved);
        AuditDiff.compareMaps(auditBefore, auditState(saved));
        afterBillingTermsChanged(saved, oldEndDate, oldStatus);

        return toResponse(saved, false, null);
    }

    /**
     * Audit uchun guruhning odam o'qiydigan holati (eski → yangi solishtiriladi). {@code endDate} va {@code status} —
     * alohida ({@link #afterBillingTermsChanged}), shuning uchun bu yerda yo'q.
     */
    private Map<String, Object> auditState(Group g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("groupName", g.getGroupName());
        m.put("course", g.getCourse() != null ? g.getCourse().getCourseName() : null);
        m.put("teacher", g.getTeacher() != null
            ? (g.getTeacher().getFirstName() + " " + g.getTeacher().getLastName()).trim() : null);
        m.put("classroom", g.getClassroom() != null
            ? firstNonBlank(g.getClassroom().getRoomName(), g.getClassroom().getRoomNumber()) : g.getRoom());
        m.put("maxStudents", g.getMaxStudents());
        m.put("startDate", g.getStartDate());
        m.put("lessonType", g.getLessonType());
        m.put("levelId", g.getLevelId());
        m.put("notes", g.getNotes());
        m.put("schedule", g.getId() != null ? scheduleText(g.getId()) : null);
        return m;
    }

    /** "MONDAY 09:00-10:30 (101); WEDNESDAY 09:00-10:30 (101)" — jadval o'zgarishini bitta qatorda ko'rsatish uchun. */
    private String scheduleText(Long groupId) {
        List<GroupScheduleDay> days = groupScheduleDayRepository.findByGroup_IdOrderByDayOfWeekAsc(groupId);
        if (days.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (GroupScheduleDay d : days) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(d.getDayOfWeek()).append(' ')
                .append(d.getStartTime() != null ? d.getStartTime() : "?").append('-')
                .append(d.getEndTime() != null ? d.getEndTime() : "?");
            if (d.getRoom() != null) {
                sb.append(" (").append(firstNonBlank(d.getRoom().getRoomName(), d.getRoom().getRoomNumber())).append(')');
            }
        }
        return sb.toString();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    /**
     * R3 (billing-v2 §14.3): {@code end_date} yoki holat o'zgarsa — shu tranzaksiyada yetishmagan davrlar yoziladi
     * va snapshot'lar yangilanadi ({@link GroupEndDateService#catchUp}); o'zgarish va natija audit yozuviga kiradi.
     */
    private void afterBillingTermsChanged(Group group, LocalDate oldEndDate, GroupStatus oldStatus) {
        if (java.util.Objects.equals(oldEndDate, group.getEndDate()) && oldStatus == group.getStatus()) {
            return;
        }
        AuditContext.change("endDate", oldEndDate, group.getEndDate());
        AuditContext.change("status", oldStatus, group.getStatus());
        groupRepository.flush();
        GroupEndDateDtos.CatchUp result = groupEndDateService.catchUp(group);
        if (result.periods() > 0 || result.recalculated() > 0) {
            AuditContext.change("billingCatchUp", null, result.enrollments() + " yozilma, " + result.periods()
                + " yangi davr, " + result.recalculated() + " qayta hisoblangan, jami "
                + result.amount().toPlainString() + " so'm: " + result.rows().stream()
                    .map(r -> "sg#" + r.studentGroupId() + " "
                        + r.periods().stream().map(p -> p.start() + " " + p.amount().toPlainString())
                            .collect(Collectors.joining(","))
                        + r.recalculated().stream().map(c -> " [" + c.start() + " " + c.oldAmount().toPlainString()
                            + "→" + c.newAmount().toPlainString() + "]").collect(Collectors.joining()))
                    .collect(Collectors.joining("; ")));
            AuditContext.summary("Guruh o'zgartirildi: " + group.getGroupName() + "; hisob tiklandi — "
                + result.periods() + " davr, " + result.recalculated() + " qayta hisob, "
                + result.amount().toPlainString() + " so'm");
        }
    }

    /**
     * Avval {@code scheduleDays}, bo‘sh bo‘lsa {@code schedules} (legacy) dan birlashtiriladi.
     */
    private List<GroupRequest.ScheduleDayRequest> resolveScheduleDays(GroupRequest request) {
        List<GroupRequest.ScheduleDayRequest> days = request.getScheduleDays();
        if (days != null && !days.isEmpty()) {
            return days;
        }
        if (days != null) {
            return days;
        }
        if (request.getSchedules() != null) {
            if (request.getSchedules().isEmpty()) {
                return List.of();
            }
            return request.getSchedules().stream()
                .map(this::fromLegacyScheduleEntry)
                .collect(Collectors.toList());
        }
        return null;
    }

    private GroupRequest.ScheduleDayRequest fromLegacyScheduleEntry(GroupRequest.ScheduleRequest s) {
        GroupRequest.ScheduleDayRequest d = new GroupRequest.ScheduleDayRequest();
        if (s == null) {
            return d;
        }
        d.setDayOfWeek(s.getDayOfWeek());
        d.setStartTime(s.getStartTime());
        d.setEndTime(s.getEndTime());
        d.setRoomId(s.getRoomId());
        d.setRoomNumber(s.getRoomNumber());
        return d;
    }

    private void saveScheduleDays(Group group, List<GroupRequest.ScheduleDayRequest> days) {
        if (days == null) {
            return;
        }
        groupScheduleDayRepository.deleteByGroup_Id(group.getId());

        for (GroupRequest.ScheduleDayRequest dayReq : days) {
            if (dayReq.getDayOfWeek() == null || dayReq.getDayOfWeek().isBlank()) {
                continue;
            }

            Classroom room = null;
            if (dayReq.getRoomId() != null) {
                room = classroomRepository
                    .findById(dayReq.getRoomId()).orElse(null);
            } else if (dayReq.getRoomNumber() != null && !dayReq.getRoomNumber().isBlank()) {
                room = classroomRepository
                    .findByRoomNumberIgnoreCase(dayReq.getRoomNumber().trim())
                    .orElse(null);
            }
            if (room == null && group.getClassroom() != null) {
                room = group.getClassroom();
            }
            
            // Validate conflict BEFORE saving
            if (room != null && dayReq.getStartTime() != null && !dayReq.getStartTime().isBlank()
                    && dayReq.getEndTime() != null && !dayReq.getEndTime().isBlank()) {
                validateRoomConflict(group, 
                    dayReq.getDayOfWeek().trim(),
                    dayReq.getStartTime(),
                    dayReq.getEndTime(),
                    room);
            }

            GroupScheduleDay scheduleDay = new GroupScheduleDay();
            scheduleDay.setGroup(group);
            scheduleDay.setDayOfWeek(dayReq.getDayOfWeek().trim());
            scheduleDay.setStartTime(dayReq.getStartTime());
            scheduleDay.setEndTime(dayReq.getEndTime());
            scheduleDay.setRoom(room);

            groupScheduleDayRepository.save(scheduleDay);
        }

        syncTimetableFromScheduleDays(group, days);
    }

    private void validateRoomConflict(Group currentGroup,
            String dayOfWeek, String startTime, String endTime,
            Classroom room) {
        
        if (room == null) return;
        
        List<GroupScheduleDay> conflicts = 
            groupScheduleDayRepository.findByRoomAndDayOfWeek(
                room, dayOfWeek);
        
        for (GroupScheduleDay existing : conflicts) {
            if (existing.getGroup().getId()
                    .equals(currentGroup.getId())) continue;
            
            LocalTime newStart = parseScheduleTime(startTime);
            LocalTime newEnd = parseScheduleTime(endTime);
            LocalTime exStart = parseScheduleTime(existing.getStartTime());
            LocalTime exEnd = parseScheduleTime(existing.getEndTime());
            
            if (newStart == null || newEnd == null || exStart == null || exEnd == null) {
                continue;
            }
            
            boolean overlaps = newStart.isBefore(exEnd) && 
                               newEnd.isAfter(exStart);
            
            if (overlaps) {
                throw new BadRequestException(
                    String.format(
                        "Xona %s da %s kuni %s-%s vaqtida " +
                        "allaqachon '%s' guruhi dars o'tmoqda! " +
                        "Boshqa xona yoki vaqt tanlang.",
                        room.getRoomNumber(),
                        dayToUzbek(dayOfWeek),
                        exStart, exEnd,
                        existing.getGroup().getGroupName()
                    )
                );
            }
        }
    }

    private String dayToUzbek(String day) {
        return switch (day.toUpperCase()) {
            case "MONDAY" -> "Dushanba";
            case "TUESDAY" -> "Seshanba";
            case "WEDNESDAY" -> "Chorshanba";
            case "THURSDAY" -> "Payshanba";
            case "FRIDAY" -> "Juma";
            case "SATURDAY" -> "Shanba";
            case "SUNDAY" -> "Yakshanba";
            default -> day;
        };
    }

    /**
     * Rebuilds {@link Timetable} rows from {@code scheduleDays} (delete all for group, then insert).
     */
    private void syncTimetableFromScheduleDays(Group group, List<GroupRequest.ScheduleDayRequest> days) {
        timetableRepository.deleteByGroup_Id(group.getId());

        Group persisted = groupRepository.findById(group.getId())
            .orElseThrow(() -> new ResourceNotFoundException("Group", group.getId()));

        if (days == null || days.isEmpty()) {
            log.debug("Timetable cleared for group id={}", group.getId());
            return;
        }

        for (GroupRequest.ScheduleDayRequest dayReq : days) {
            if (dayReq.getDayOfWeek() == null || dayReq.getDayOfWeek().isBlank()) {
                continue;
            }

            LocalTime start = parseScheduleTime(dayReq.getStartTime());
            LocalTime end = parseScheduleTime(dayReq.getEndTime());
            if (start == null || end == null) {
                log.warn("Skip timetable row for group {} — invalid times: {} - {}",
                    group.getId(), dayReq.getStartTime(), dayReq.getEndTime());
                continue;
            }

            Timetable tt = Timetable.builder()
                .group(persisted)
                .dayOfWeek(dayReq.getDayOfWeek().trim())
                .startTime(start)
                .endTime(end)
                .teacher(persisted.getTeacher())
                .build();

            if (tt.getTeacher() == null && persisted.getTeacher() != null) {
                tt.setTeacher(persisted.getTeacher());
            }

            if (persisted.getCourse() != null) {
                tt.setSubjectName(persisted.getCourse().getCourseName());
            }

            if (dayReq.getRoomId() != null) {
                classroomRepository.findById(dayReq.getRoomId()).ifPresent(tt::setClassroom);
            } else if (dayReq.getRoomNumber() != null && !dayReq.getRoomNumber().isBlank()) {
                classroomRepository.findByRoomNumberIgnoreCase(dayReq.getRoomNumber().trim())
                    .ifPresent(tt::setClassroom);
            }
            // Fallback: group default classroom
            if (tt.getClassroom() == null && persisted.getClassroom() != null) {
                tt.setClassroom(persisted.getClassroom());
            }

            timetableRepository.save(tt);
        }

        log.info("Timetable auto-created for group: {}", persisted.getGroupName());
    }

    private static LocalTime parseScheduleTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        try {
            return LocalTime.parse(s);
        } catch (DateTimeParseException e) {
            try {
                return LocalTime.parse(s + ":00");
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    @Transactional
    @Audited(action = AuditAction.UPDATE, entity = "Group",
        summary = "'Guruh holati o''zgardi: ' + #result.groupName + ' -> ' + #status",
        entityId = "#id", label = "#result.groupName")
    public GroupResponse updateStatus(Long id, String status) {
        Group group = findById(id);
        GroupStatus oldStatus = group.getStatus();
        GroupStatus newStatus = parseStatus(status);
        groupEndDateService.validateNotPast(group.getEndDate(), newStatus);
        group.setStatus(newStatus);
        Group saved = groupRepository.save(group);
        afterBillingTermsChanged(saved, saved.getEndDate(), oldStatus);
        return toResponse(saved, false, null);
    }

    @Transactional
    @Audited(action = AuditAction.DELETE, entity = "Group", entityId = "#id")
    public void deleteGroup(Long id) {
        Group group = findById(id);
        AuditContext.label(group.getGroupName());
        AuditContext.change("status", group.getStatus(), GroupStatus.CANCELLED);
        group.setStatus(GroupStatus.CANCELLED);
        groupRepository.save(group);
    }

    @Transactional
    @Audited(action = AuditAction.CREATE, entity = "StudentGroup",
        summary = "'O''quvchi guruhga qo''shildi'",
        entityId = "#request.studentId")
    public List<com.crm.dto.response.ManualTransferDtos.Warning> addStudentToGroup(StudentGroupRequest request) {
        Student student = studentRepository.findById(request.getStudentId())
            .orElseThrow(() -> new ResourceNotFoundException("Student", request.getStudentId()));
        Group group = findById(request.getGroupId());
        com.crm.entity.enums.StudentStatus statusBefore = student.getStatus();

        long currentCount = studentGroupRepository.countByGroupIdAndIsActiveTrue(request.getGroupId());
        if (group.getMaxStudents() != null && currentCount >= group.getMaxStudents()) {
            throw new BadRequestException("Guruh to'lgan! Max: " + group.getMaxStudents());
        }

        if (studentGroupRepository.findByStudentIdAndGroupIdAndIsActiveTrue(
                request.getStudentId(), request.getGroupId())
            .isPresent()) {
            throw new BadRequestException("O'quvchi bu guruhda allaqachon ro'yxatda");
        }

        LocalDate joinDate = request.getJoinDate() != null ? request.getJoinDate() : LocalDate.now();
        // R5 (billing-v2 §14.5): hisob boshlanishi standarti — guruhga qo'shilgan sana
        LocalDate paymentStart = request.getPaymentStartDate() != null
            ? request.getPaymentStartDate() : joinDate;
        boolean isTrial = Boolean.TRUE.equals(request.getIsTrial());
        PaymentType paymentType = request.getPaymentType() != null
            ? request.getPaymentType() : PaymentType.MONTHLY;

        // Qo'lda ko'chirishning oldini olish (bloklamaydi): balansli muzlatilgan yozilma — USE_RESUME;
        // boshqa faol / yaqinda yopilgan yozilma — USE_TRANSFER
        List<com.crm.dto.response.ManualTransferDtos.Warning> warnings =
            transferAdvisor.addToGroupAdvice(student.getId(), group.getId(), paymentStart);

        BigDecimal fee = request.getMonthlyFee() != null
            ? request.getMonthlyFee()
            : (request.getMonthlyPriceOverride() != null
                ? request.getMonthlyPriceOverride()
                : (group.getCourse() != null && group.getCourse().getMonthlyPrice() != null
                    ? group.getCourse().getMonthlyPrice()
                    : BigDecimal.ZERO));

        BigDecimal lessonPrice = request.getLessonPrice();
        if (lessonPrice == null && group.getCourse() != null) {
            lessonPrice = group.getCourse().getLessonPrice();
        }


        student.setPaymentStartDate(paymentStart);
        if (paymentType == PaymentType.MONTHLY) {
            student.setMonthlyFee(fee);
        }
        studentRepository.save(student);

        StudentGroup sg = StudentGroup.builder()
            .student(student)
            .group(group)
            .joinDate(joinDate)
            .paymentStartDate(paymentStart)
            .nextPaymentDate(paymentStart)
            .studyFormat(request.getStudyFormat())
            .isTrial(isTrial)
            .isActive(true)
            // Billing v2 (§3.5, §9.5): chegirma 0..100 (null → 0), override faqat kurs narxidan farq qilsa
            .discountPercentage(com.crm.billing.EnrollmentPricing.requestDiscount(request.getDiscountPercentage()))
            .monthlyPriceOverride(com.crm.billing.EnrollmentPricing.explicitOverride(fee, group.getCourse()))
            .paymentType(paymentType)
            .lessonPrice(lessonPrice)
            .balance(BigDecimal.ZERO)
            .notes(request.getNotes())
            .lessonsAttended(0)
            .build();

        studentGroupRepository.save(sg);
        studentGroupRepository.flush();
        // recalculate → snapshot → StudentStatusService: yangi faol yozilma → ACTIVE (LEFT/FROZEN dan ham)
        LocalDate studentNext = paymentScheduleService.recalculateForStudent(student);
        studentStatusService.recordIfChanged(student, statusBefore, "ENROLLED",
            "Guruhga qo'shildi: " + group.getGroupName());
        enrollmentAudit.enroll(student, statusBefore, sg);
        log.info("addStudentToGroup student={} sg={} paymentType={} paymentStart={} → student.nextPaymentDate={}",
            student.getId(), sg.getId(), paymentType, paymentStart, studentNext);
        return warnings;
    }

    @Transactional
    @Audited(action = AuditAction.DELETE, entity = "StudentGroup",
        summary = "'O''quvchi guruhdan chiqarildi'",
        entityId = "#studentId")
    public void removeStudentFromGroup(Long studentId, Long groupId) {
        // DELETE /groups/{g}/students/{s}: sababsiz chiqarish — remove-student bilan bitta yo'l
        removeStudentFromGroup(groupId, studentId, null, null, null);
    }

    @Transactional
    @Audited(action = AuditAction.DELETE, entity = "StudentGroup",
        summary = "'O''quvchi guruhdan chiqarildi: ' + #reason",
        entityId = "#studentId")
    public void removeStudentFromGroup(Long groupId, Long studentId,
            String reason, String notes) {
        removeStudentFromGroup(groupId, studentId, reason, notes, null);
    }

    @Transactional
    @Audited(action = AuditAction.DELETE, entity = "StudentGroup",
        summary = "'O''quvchi guruhdan chiqarildi: ' + #reason",
        entityId = "#studentId")
    public List<com.crm.dto.response.ManualTransferDtos.TransferWarning> removeStudentFromGroup(Long groupId,
            Long studentId, String reason, String notes, com.crm.entity.enums.ExitReasonCode reasonCode) {
        Student student = studentRepository.findById(studentId)
            .orElseThrow(() -> new ResourceNotFoundException("Student", studentId));
        com.crm.entity.enums.StudentStatus statusBefore = student.getStatus();
        String previousStatus = student.getStatus() != null ? student.getStatus().name() : "ACTIVE";
        // Billing v2 (§6.10): yopish ledger/accrual bilan — balans SG da qoladi. O'quvchi holati
        // (boshqa faol yozilma qolmasa LEFT / GRADUATED / SUSPENDED) — StudentStatusService, refresh ichida
        StudentGroup closed = enrollmentLifecycleService.leave(studentId, groupId, reason, notes, reasonCode);

        // Save to student history
        StudentStatusHistory history = new StudentStatusHistory();
        history.setStudent(student);
        history.setFromStatus(previousStatus);
        history.setToStatus(student.getStatus() != null ? student.getStatus().name() : previousStatus);
        history.setReason(reason);
        history.setNotes(notes);
        history.setChangedAt(LocalDateTime.now());
        studentStatusHistoryRepository.save(history);
        enrollmentAudit.leave(student, statusBefore, closed, reason, notes);
        // TRANSFERRED + boshqa faol yozilma — "Guruhga ko'chirish" ishlatilmagan (bloklamaydi)
        return transferAdvisor.exitWarnings(closed, reason, reasonCode);
    }

    /** Daraja (V87): 0 — yo'q (olib tashlash); mavjud bo'lmasa — 404 {@code book.level.notFound}. */
    private Long levelOrNull(Long levelId) {
        if (levelId == null || levelId == 0) {
            return null;
        }
        if (!studyLevelRepository.existsById(levelId)) {
            throw com.crm.exception.CodedException.notFound("book.level.notFound", levelId);
        }
        return levelId;
    }

    /** POST, PUT va PATCH /status uchun yagona tahlil; noto'g'ri qiymat — 400. */
    private static com.crm.entity.enums.LessonType parseLessonType(String raw) {
        com.crm.entity.enums.LessonType type = com.crm.entity.enums.LessonType.parseOrNull(raw);
        if (type == null) {
            throw com.crm.exception.CodedException.badRequest("group.lessonType.invalid", raw);
        }
        return type;
    }

    private GroupStatus parseStatus(String raw) {
        if (isBlank(raw)) {
            throw new BadRequestException(messages.get("group.status.invalid", String.valueOf(raw)));
        }
        try {
            return GroupStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(messages.get("group.status.invalid", raw));
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    public Group findById(Long id) {
        return groupRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Group", id));
    }

    private List<GroupResponse.ScheduleDayResponse> mapScheduleDays(Long groupId) {
        return mapToScheduleDayResponses(
            groupScheduleDayRepository.findByGroup_IdOrderByDayOfWeekAsc(groupId));
    }

    private List<GroupResponse.ScheduleDayResponse> mapToScheduleDayResponses(List<GroupScheduleDay> savedDays) {
        return savedDays.stream()
            .map(d -> GroupResponse.ScheduleDayResponse.builder()
                .id(d.getId())
                .dayOfWeek(d.getDayOfWeek())
                .startTime(d.getStartTime() != null ? d.getStartTime() : null)
                .endTime(d.getEndTime() != null ? d.getEndTime() : null)
                .roomNumber(d.getRoom() != null ? d.getRoom().getRoomNumber() : null)
                .roomId(d.getRoom() != null ? d.getRoom().getId() : null)
                .build())
            .collect(Collectors.toList());
    }

    private List<ScheduleResponse> mapToScheduleResponses(List<GroupScheduleDay> savedDays) {
        return savedDays.stream()
            .map(d -> ScheduleResponse.builder()
                .id(d.getId())
                .dayOfWeek(parseDayOfWeekSafe(d.getDayOfWeek()))
                .startTime(parseScheduleTime(d.getStartTime()))
                .endTime(parseScheduleTime(d.getEndTime()))
                .roomId(d.getRoom() != null ? d.getRoom().getId() : null)
                .roomNumber(d.getRoom() != null ? d.getRoom().getRoomNumber() : null)
                .build())
            .collect(Collectors.toList());
    }

    private static DayOfWeek parseDayOfWeekSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return DayOfWeek.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Map<Long, Integer> loadActiveStudentCountsByGroup() {
        Map<Long, Integer> counts = new HashMap<>();
        for (Object[] row : studentGroupRepository.countActiveStudentsGroupedByGroupId()) {
            Long groupId = row[0] instanceof Number n ? n.longValue() : null;
            int count = row[1] instanceof Number n ? n.intValue() : 0;
            if (groupId != null) {
                counts.put(groupId, count);
            }
        }
        return counts;
    }

    private GroupResponse toResponse(Group g, boolean includeMembers, Integer currentStudentsOverride) {
        return toResponse(g, includeMembers, currentStudentsOverride,
            groupScheduleDayRepository.findByGroup_IdOrderByDayOfWeekAsc(g.getId()));
    }

    /** @param savedDays guruhning jadval kunlari (ro'yxatda hamma guruh uchun bitta so'rov bilan yuklanadi). */
    private GroupResponse toResponse(Group g, boolean includeMembers, Integer currentStudentsOverride,
                                     List<GroupScheduleDay> savedDays) {
        List<ScheduleResponse> schedules = mapToScheduleResponses(savedDays);
        List<GroupResponse.ScheduleDayResponse> scheduleDays = mapToScheduleDayResponses(savedDays);

        List<GroupResponse.StudentSummary> members = null;
        int currentForResponse;
        if (includeMembers) {
            List<StudentGroup> activeInGroup = studentGroupRepository.findActiveByGroupId(g.getId());
            currentForResponse = activeInGroup.size();
            members = activeInGroup.stream()
                .map(sg -> {
                    Student st = sg.getStudent();
                    String name = st.getFirstName() + " " + st.getLastName();
                    LocalDate joined = sg.getJoinDate();
                    BigDecimal fee = st.getMonthlyFee() != null
                        ? st.getMonthlyFee()
                        : com.crm.billing.EnrollmentPricing.monthlyFee(sg);
                    LocalDate payStart = st.getPaymentStartDate() != null
                        ? st.getPaymentStartDate()
                        : sg.getPaymentStartDate();
                    LocalDate nextDue = st.getNextPaymentDate() != null
                        ? st.getNextPaymentDate()
                        : sg.getNextPaymentDate();
                    String payStatus = st.getPaymentStatus() != null
                        ? st.getPaymentStatus().name()
                        : (sg.getPaymentStatus() != null ? sg.getPaymentStatus().name() : null);
                    if (payStatus == null) {
                        payStatus = PaymentStatus.PENDING.name();
                    }
                    return GroupResponse.StudentSummary.builder()
                        .studentId(st.getId())
                        .fullName(name)
                        .studentName(name)
                        .phone(st.getPhone())
                        .joinedAt(joined)
                        .joinDate(joined)
                        .paymentStatus(payStatus)
                        .paymentStartDate(payStart)
                        .nextPaymentDate(nextDue)
                        .monthlyFee(fee)
                        .status(st.getStatus() != null ? st.getStatus().name() : null)
                        .build();
                })
                .collect(Collectors.toList());
        } else if (currentStudentsOverride != null) {
            currentForResponse = currentStudentsOverride;
        } else {
            currentForResponse = (int) studentGroupRepository.countByGroupIdAndIsActiveTrue(g.getId());
        }

        BigDecimal coursePrice = g.getCourse() != null && g.getCourse().getMonthlyPrice() != null
            ? g.getCourse().getMonthlyPrice()
            : BigDecimal.ZERO;
        // Group o'z monthlyFee maydoniga ega emas — narx Course.monthlyPrice da
        BigDecimal monthlyFee = coursePrice;

        if (coursePrice.compareTo(BigDecimal.ZERO) <= 0) {
            log.warn("Group id={} name='{}' coursePrice=0 — kurs narxi to'ldirilmagan",
                g.getId(), g.getGroupName());
        }

        return GroupResponse.builder()
            .id(g.getId())
            .uuid(g.getUuid())
            .groupName(g.getGroupName())
            .courseId(g.getCourse().getId())
            .courseName(g.getCourse().getCourseName())
            .teacherId(g.getTeacher() != null ? g.getTeacher().getId() : null)
            .teacherName(g.getTeacher() != null
                ? g.getTeacher().getFirstName() + " " + g.getTeacher().getLastName() : null)
            .room(g.getRoom())
            .classroomId(g.getClassroom() != null ? g.getClassroom().getId() : null)
            .classroomName(g.getClassroom() != null ? classroomDisplayName(g.getClassroom()) : null)
            .monthlyFee(monthlyFee)
            .coursePrice(coursePrice)
            .maxStudents(g.getMaxStudents())
            .currentStudents(currentForResponse)
            .startDate(g.getStartDate())
            .endDate(g.getEndDate())
            .notes(g.getNotes())
            .status(g.getStatus())
            .lessonType(g.getLessonType())
            .levelId(g.getLevelId())
            .levelName(g.getLevelId() != null
                ? studyLevelRepository.findById(g.getLevelId()).map(com.crm.entity.StudyLevel::getName).orElse(null) : null)
            .schedules(schedules)
            .scheduleDays(scheduleDays)
            .studentGroups(members)
            .students(members)
            .createdAt(g.getCreatedAt())
            .build();
    }

    private void applyClassroom(Group group, Long classroomId) {
        if (classroomId != null) {
            Classroom classroom = classroomRepository.findById(classroomId)
                .orElseThrow(() -> new ResourceNotFoundException("Classroom", classroomId));
            group.setClassroom(classroom);
            if (group.getRoom() == null || group.getRoom().isBlank()) {
                group.setRoom(classroomDisplayName(classroom));
            }
        } else {
            group.setClassroom(null);
        }
    }

    private static String classroomDisplayName(Classroom c) {
        if (c.getRoomNumber() != null && !c.getRoomNumber().isBlank()) {
            return c.getRoomNumber();
        }
        return c.getRoomName();
    }

    @Transactional
    public Map<String, Integer> linkTimetableRoomsFromGroups() {
        List<Timetable> orphans = timetableRepository.findAllWithNullClassroom();
        int updated = 0;
        int skipped = 0;
        for (Timetable t : orphans) {
            Group g = t.getGroup();
            if (g != null && g.getClassroom() != null) {
                t.setClassroom(g.getClassroom());
                timetableRepository.save(t);
                updated++;
            } else {
                skipped++;
            }
        }
        return Map.of("updated", updated, "skipped", skipped);
    }
}
