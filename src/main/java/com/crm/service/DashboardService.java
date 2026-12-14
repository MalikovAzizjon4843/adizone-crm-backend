package com.crm.service;

import com.crm.billing.BillingStatusService;
import com.crm.billing.DebtorService;
import com.crm.dto.response.DashboardStatsDto;
import com.crm.entity.enums.GroupStatus;
import com.crm.entity.enums.StudentStatus;
import com.crm.repository.GroupRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.PaymentRepository;
import com.crm.repository.StudentGroupRepository;
import com.crm.repository.StudentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Service
@RequiredArgsConstructor
public class DashboardService {

    private final StudentRepository studentRepository;
    private final StudentGroupRepository studentGroupRepository;
    private final GroupRepository groupRepository;
    private final LeadRepository leadRepository;
    private final LeadStageService leadStageService;
    private final PaymentRepository paymentRepository;
    private final DebtorService debtorService;
    private final BillingStatusService billingStatusService;

    @Transactional(readOnly = true)
    public DashboardStatsDto getStats() {
        LocalDate now = LocalDate.now();
        LocalDate monthStart = now.withDayOfMonth(1);
        LocalDateTime from = monthStart.atStartOfDay();
        LocalDateTime to = now.atTime(LocalTime.MAX);

        DashboardStatsDto dto = new DashboardStatsDto();

        // V101: vakansiya (HR) voronkasi lidlari "yangi buyurtma" ga kirmaydi
        dto.setNewOrders(leadRepository.countByCreatedAtBetweenExcluding(from, to,
            leadStageService.nonSalesCodesForQuery()));
        dto.setFirstLessonStudents(
            studentGroupRepository.countDistinctByFirstLessonDateBetween(monthStart, now));
        dto.setNewStudents(studentRepository.countByCreatedAtBetween(from, to));
        dto.setActiveStudents(studentRepository.countByStatus(StudentStatus.ACTIVE));
        dto.setLeftFromOrder(leadRepository.countByStatus(leadStageService.rejectedCode()));
        dto.setLeftFromActive(
            studentGroupRepository.countDistinctLeftBetween(monthStart, now));
        dto.setNewLeftStudents(
            studentRepository.countByStatusAndUpdatedAtBetween(StudentStatus.LEFT, from, to));
        // Billing v2 yagona ta'rifi (§4.5): kamida bitta OVERDUE SG
        dto.setDebtors(debtorService.countDebtors(billingStatusService.today()));
        dto.setGroups(groupRepository.countByStatus(GroupStatus.ACTIVE));
        dto.setFirstPaymentStudents(paymentRepository.countFirstPaymentsThisMonth(monthStart));
        dto.setFrozen(studentRepository.countByStatus(StudentStatus.FROZEN));
        dto.setArchived(studentRepository.countByStatus(StudentStatus.ARCHIVED));

        return dto;
    }
}
