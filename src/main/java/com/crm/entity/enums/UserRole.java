package com.crm.entity.enums;

public enum UserRole {
    SUPER_ADMIN,
    ADMIN,
    SALES_MANAGER,
    /** Sotuv bo'limi rahbari: barcha lidlar va vazifalar, operator tayinlash, funnel/operators dashboardi. */
    SALES_HEAD,
    /**
     * Targetolog (V103) — faqat o'qish: sotuv voronkalari lidlari (mas'ulidan qat'i nazar), bosqichlar, rad etish
     * sabablari, Meta reklama / UTM atributsiyasi, lid analitikasi. Hech narsani o'zgartirmaydi, eksport yo'q, lid
     * mas'uli bo'lmaydi, bildirishnoma olmaydi. Ruxsatlar — {@code com.crm.security.TargetologAccess}.
     */
    TARGETOLOG,
    TEACHER,
    ACCOUNTANT,
    STUDENT,
    PARENT
}
