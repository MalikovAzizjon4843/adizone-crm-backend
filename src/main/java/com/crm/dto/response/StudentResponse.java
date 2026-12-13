package com.crm.dto.response;

import com.crm.entity.enums.ExitReasonCode;
import com.crm.entity.enums.MarketingSource;
import com.crm.entity.enums.StudyFormat;
import com.crm.entity.enums.PaymentStatus;
import com.crm.entity.enums.StudentStatus;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StudentResponse {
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
    /** Billing v2: Σ c(sg) — faol MONTHLY SG lar, chegirmadan keyin (§8). */
    private BigDecimal monthlyFee;
    /** Σ sg.balance (barcha SG). Bir SG ning ortiqchasi boshqasining qarzini yopmaydi. */
    private BigDecimal balance;
    /** Billing v2: Σ max(0, −sg.balance). */
    private BigDecimal debt;
    /** Billing v2: eng yaqin nextPaymentDate dagi summalar. */
    private BigDecimal nextPaymentAmount;
    private LocalDateTime createdAt;
    /**
     * "O'quvchi bo'lgan sana" ({@code com.crm.service.StudentSince}): birinchi sinov bo'lmagan yozilma / sinovdan
     * o'tgan kun, yo'q bo'lsa {@code createdAt} sanasi. Faqat ro'yxat ({@code GET /api/students}) javobida to'ldiriladi.
     */
    private LocalDate studentSince;

    // ── Joriy guruh yo'q bo'lsa (chiqib ketgan / muzlatilgan) — oxirgi guruh ──
    /** Oxirgi yopilgan (muzlatilgan ham) yozilmaning guruhi; joriy guruh bo'lsa yoki yozilma yo'q bo'lsa null. */
    private LastGroup lastGroup;
    /** {@link #lastGroup} yozilmasining yopilish sababi (muzlatish ham — {@code FROZEN}). */
    private ExitReasonCode exitReasonCode;
    /** {@link ExitReasonCode#getLabel()} — o'zbekcha nomi. */
    private String exitReasonLabel;

    // ── Chiqish / muzlatish sanalari ({@code com.crm.service.StudentExitDates}) ──
    /**
     * Oxirgi chiqish sanasi ({@code leave_date ?? exit_date}) — muzlatish EMAS. Faqat ochiq (faol yoki muzlatilgan)
     * yozilmasi qolmagan o'quvchida; aks holda null.
     */
    private LocalDate leftAt;
    /** {@link #leftAt} yozilmasining sababi (kod + nomi). */
    private LeftReason leftReason;
    /** {@link #leftAt} yozilmasining guruhi. */
    private String leftGroupName;
    /** Joriy muzlatish sanasi — hozir muzlatilgan yozilmalarning eng kechgisi; yo'q bo'lsa null. */
    private LocalDate frozenAt;
    /** {@link #frozenAt} yozilmasining guruhi. */
    private String frozenGroupName;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LeftReason {
        private ExitReasonCode code;
        private String label;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LastGroup {
        private Long id;
        private String name;
        private Long teacherId;
        private String teacherName;
    }
}
