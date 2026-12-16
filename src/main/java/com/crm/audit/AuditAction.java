package com.crm.audit;

/** Audit amallarining nomlari — enum emas, chunki ustun VARCHAR va kengaytiriladigan. */
public final class AuditAction {

    public static final String CREATE = "CREATE";
    public static final String UPDATE = "UPDATE";
    public static final String DELETE = "DELETE";
    public static final String LOGIN = "LOGIN";
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    public static final String EXPORT = "EXPORT";
    public static final String IMPORT = "IMPORT";
    public static final String PAYMENT = "PAYMENT";
    /** Billing v2: to'lov bekor qilindi (§6.4). */
    public static final String PAYMENT_CANCEL = "PAYMENT_CANCEL";
    /** Billing v2: o'quvchiga pul qaytarildi (REFUND_PAYOUT, §13 #24). */
    public static final String REFUND = "REFUND";
    public static final String REPAIR = "REPAIR";
    /** Qo'lda kiritilgan kassa yozuvi SA tomonidan bekor qilindi (REVERSAL, V104). */
    public static final String CASH_VOID = "CASH_VOID";

    /** Lid bosqichi o'zgardi — kim, qaysi bosqichdan qaysi bosqichga. */
    public static final String STATUS_CHANGE = "STATUS_CHANGE";

    /** Lid operatorga biriktirildi yoki vazifa mas'uli o'zgardi. */
    public static final String ASSIGN = "ASSIGN";

    /** Lidga izoh yozildi. */
    public static final String COMMENT = "COMMENT";

    /** Vazifa natija bilan yopildi. */
    public static final String TASK_DONE = "TASK_DONE";
    /** Guruhga ommaviy ko'chirish (phase6-api §5). */
    public static final String TRANSFER = "TRANSFER";
    /** Qo'lda ko'chirish (chiqarish + qo'shish) transfer natijasiga tenglandi. */
    public static final String REPAIR_MANUAL_TRANSFER = "REPAIR_MANUAL_TRANSFER";
    /** Eski transferlarga ko'chirilgan davr yozildi (V100) va muzlatish qaytarimi tiklandi. */
    public static final String REPAIR_TRANSFER_CARRY = "REPAIR_TRANSFER_CARRY";

    private AuditAction() {
    }
}
