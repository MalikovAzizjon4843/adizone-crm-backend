package com.crm.dto.request;

import lombok.Data;

import java.time.LocalDate;

/**
 * {@code PATCH /api/students/{id}/freeze-date} va {@code POST …/freeze-date/preview}: allaqachon muzlatilgan yozilmaning
 * muzlatish sanasini o'zgartirish. Yozilma — {@code studentGroupId}, yoki {@code groupId} bo'yicha eng oxirgi muzlatilgani,
 * yoki o'quvchining yagona muzlatilgan yozilmasi.
 */
@Data
public class FreezeDateChangeRequest {
    private Long studentGroupId;
    private Long groupId;
    /** Yangi muzlatish sanasi: {@code ≤ bugun}, bugundan ko'pi bilan 31 kun oldin, join_date va oxirgi davomatdan oldin emas. */
    private LocalDate frozenFrom;
    /** Majburiy (PATCH). */
    private String note;
}
