package com.crm.dto.response;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Lid "Lenta"si — kursorli shakl ({@code GET /api/leads/{id}/timeline?before=&limit=}).
 *
 * @param items      hodisalar, eng yangisi birinchi ({@code at DESC, id DESC})
 * @param nextBefore keyingi (eskiroq) sahifa uchun {@code before} qiymati; {@code hasMore = false} bo'lsa null
 * @param hasMore    yana eskiroq hodisa bormi
 * @param openTasks  lidning ochiq vazifalari (muddat bo'yicha) — faqat birinchi sahifada ({@code before} yo'q), aks
 *                   holda null
 */
public record LeadFeedResponse(List<Event> items, String nextBefore, boolean hasMore, List<TaskResponse> openTasks) {

    /**
     * Bitta hodisa.
     *
     * @param id      barqaror kalit: {@code "<manba>:<yozuv id>[:<qism>]"} (masalan {@code task:12:done})
     * @param type    {@link com.crm.service.LeadFeedService} dagi {@code TYPE_*}
     * @param at      hodisa vaqti (Toshkent mahalliy vaqti, boshqa endpointlar bilan bir xil)
     * @param actor   kim qildi; tizim / noma'lum bo'lsa null
     * @param payload turga xos maydonlar (docs/audit/api-inventory.md → Lid lentasi)
     */
    public record Event(String id, String type, LocalDateTime at, Actor actor, Map<String, Object> payload) {
    }

    public record Actor(Long id, String name) {
    }
}
