package com.crm.dto.request;

import lombok.Data;

@Data
public class FreezeStudentRequest {
    /** Billing v2 (§6.7): faqat tanlangan yozilma; bir nechta faol guruhda majburiy. */
    private Long groupId;
    /** Default — bugun; {@code ≤ bugun}, 30 kundan eski emas, oxirgi billable davomatdan oldin emas (§13 #2). */
    private java.time.LocalDate freezeDate;
    /**
     * O'tgan sana bilan muzlatish (SA/ADMIN, {@code note} majburiy): bugundan ko'pi bilan 31 kun oldin, {@code join_date}
     * dan va oxirgi billable davomatdan oldin emas. Qaytarim shu sanadan. {@code freezeDate} bilan birga kelsa — teng bo'lsin.
     */
    private java.time.LocalDate frozenFrom;
    private String reason;
    private String note;
}
