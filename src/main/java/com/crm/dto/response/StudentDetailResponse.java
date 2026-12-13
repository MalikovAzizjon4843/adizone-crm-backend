package com.crm.dto.response;

import com.crm.entity.enums.MarketingSource;
import com.crm.entity.enums.StudyFormat;
import com.crm.entity.enums.PaymentMethod;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.StudentStatus;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StudentDetailResponse {
    private Long id;
    private UUID uuid;
    private String firstName;
    private String lastName;
    private String phone;
    private String parentPhone;
    private LocalDate birthDate;
    private String gender;
    private MarketingSource marketingSource;
    /** Qayerdan keldi (V79) — lid manbasi bilan bir xil qiymatlar; null — noma'lum. */
    private String source;
    private String sourceNote;
    private StudentStatus status;
    private String notes;
    private String address;
    private String photoUrl;
    private String admissionNumber;
    private LocalDate admissionDate;
    private Long referralStudentId;
    private Long currentGroupId;
    private String currentGroupName;
    /** Joriy guruhdagi o'qish formati. Ko'rsatilmagan bo'lsa null. */
    private StudyFormat studyFormat;
    private PaymentStatus paymentStatus;
    private LocalDate paymentStartDate;
    private LocalDate nextPaymentDate;
    private BigDecimal monthlyFee;
    private BigDecimal balance;
    /** Billing v2: Σ max(0, −sg.balance). */
    private BigDecimal debt;
    private BigDecimal nextPaymentAmount;
    private List<GroupSummary> activeGroups;
    private List<PaymentSummary> paymentHistory;
    private Map<String, Integer> attendanceSummary;
    /** Linked parents via {@code student_parents}. */
    private List<StudentParentInfo> parents;
    private LocalDateTime createdAt;
    /** Ochiq sinov yozilmasi bor va uning {@code paymentStartDate} i o'tgan (sinov muddati tugagan, to'lovli qilinmagan). */
    private Boolean trialOverdue;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GroupSummary {
        private Long groupId;
        private String groupName;
        private String courseName;
        private String teacherName;
        private String paymentStatus;
        private LocalDate joinDate;
        private LocalDate leaveDate;
        private Boolean isActive;
        private BigDecimal monthlyPrice;
        /** ONLINE yoki OFFLINE; eski yozuvlarda null. */
        private StudyFormat studyFormat;

        // ── Billing v2 (SG kesimida, §8) ──
        private Long studentGroupId;
        private String paymentType;
        private BigDecimal balance;
        private BigDecimal debt;
        private LocalDate debtSince;
        private LocalDate nextPaymentDate;
        private BigDecimal nextPaymentAmount;
        /** c(sg) yoki l(sg) — chegirmadan keyingi joriy narx. */
        private BigDecimal effectiveFee;
        private BigDecimal discountPercentage;
        /** Davr boshlanadigan oy kuni (langar kuni). */
        private Integer billingDay;
        private LocalDate paymentStartDate;
        private LocalDate frozenFrom;
        private Boolean isTrial;
        /** O'qishni tugatish sanasi (V97) — shu kuni yozilma yopiladi; null — yo'q. */
        private LocalDate plannedEndDate;
        /** Oxirgi davr summasi qo'lda; null — darslar bo'yicha. */
        private BigDecimal plannedEndAmount;
        private String plannedEndComment;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PaymentSummary {
        private Long id;
        private String receiptNumber;
        private BigDecimal amount;
        private String formattedAmount;
        private LocalDate paymentDate;
        private PaymentMethod paymentMethod;
        private String groupName;
        private PaymentStatus status;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class StudentParentInfo {
        private Long parentId;
        private String fullName;
        private String phone;
        private String address;
        private String relation;
        private Boolean isPrimary;
    }
}
