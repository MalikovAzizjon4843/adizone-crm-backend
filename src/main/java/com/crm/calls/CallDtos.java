package com.crm.calls;

import com.crm.entity.User;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * "Adizone Qo'ng'iroqlar" DTO lari (docs/design/calls.md). Vaqtlar ({@code LocalDateTime}) — Toshkent vaqti, zonasiz;
 * ilova yuboradigan {@code startedAt} — ISO-8601, zona bilan (masalan {@code 2026-11-21T05:12:00Z}).
 */
public final class CallDtos {

    private CallDtos() {
    }

    // ── Umumiy ───────────────────────────────────────────────────────────

    public record UserRef(Long id, String name, String role) {
        public static UserRef of(User u) {
            if (u == null) {
                return null;
            }
            String name = ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                + (u.getLastName() == null ? "" : u.getLastName())).trim();
            return new UserRef(u.getId(), name.isEmpty() ? u.getUsername() : name,
                u.getRole() != null ? u.getRole().name() : null);
        }
    }

    public record Ref(Long id, String name) {
    }

    /** {@code crmWebUrl} — "CRM'da ochish": {@code crmWebUrl + lookup.crmPath} ({@code app.calls.crm-web-url}). */
    public record AppSettings(boolean autoLead, int syncMaxBatch, int syncMaxAgeDays, long recordingMaxBytes,
                              int recordingRetentionDays, int requestPollSeconds, boolean fcmEnabled,
                              String latestVersion, String minSupportedVersion, String crmWebUrl) {
    }

    // ── Qurilma ──────────────────────────────────────────────────────────

    /**
     * {@code syncMode} — ALL | KNOWN_ONLY (standart ALL); {@code syncFrom} — sinxron qaysi vaqtdan (zona bilan;
     * standart — hozir, ya'ni eski qo'ng'iroqlar olinmaydi). Ikkalasi faqat YANGI qurilma qatorida qo'llanadi —
     * o'sha xodim + o'sha telefon qayta kirsa saqlangan sozlama qoladi (o'zgartirish — {@code PUT app/settings}).
     */
    public record RegisterRequest(String deviceUid, String model, String androidVersion, String appVersion,
                                  String fcmToken, String syncMode, OffsetDateTime syncFrom) {
    }

    /**
     * {@code deviceToken} — FAQAT shu javobda. {@code syncFrom} — sinxronni shu vaqtdan davom ettirish: shu telefonda
     * shu xodimning eng oxirgi sinxron qilingan qo'ng'irog'i va qurilma {@code device.syncFrom} idan kechrog'i
     * (ikkalasi yo'q bo'lsa {@code null}). {@code device} — qurilma sinxron sozlamasi.
     */
    public record RegisterResponse(Long deviceId, String deviceToken, UserRef user, LocalDateTime syncFrom,
                                   AppSettings settings, DeviceSettings device) {
    }

    /**
     * Qurilma sinxron sozlamasi ({@code GET/PUT app/settings}): {@code syncMode} — ALL | KNOWN_ONLY;
     * {@code crmWebUrl} — "CRM'da ochish" ({@link AppSettings#crmWebUrl} bilan bir xil).
     */
    public record DeviceSettings(String syncMode, LocalDateTime syncFrom, String crmWebUrl) {
    }

    /** {@code PUT app/settings}: berilmagan maydon o'zgarmaydi. {@code syncFrom} — zona bilan. */
    public record DeviceSettingsRequest(String syncMode, OffsetDateTime syncFrom) {
    }

    public record Permissions(Boolean callLog, Boolean recordingsFolder, Boolean batteryOptimizationIgnored) {
    }

    public record HeartbeatRequest(String appVersion, String androidVersion, String fcmToken, Permissions permissions) {
    }

    public record HeartbeatResponse(LocalDateTime serverTime, int pendingRequests, boolean updateAvailable,
                                    boolean upgradeRequired, AppSettings settings) {
    }

    /**
     * SA qurilmalar ro'yxati. {@code permissions} — oxirgi heartbeat'dagi holat ({@code lastHeartbeatAt}; null —
     * heartbeat hali kelmagan), {@code syncMode} / {@code syncFrom} — qurilma sinxron sozlamasi (§3.3).
     * {@code outdated} — {@code appVersion} eng so'nggi faol relizdan (V94; yo'q bo'lsa
     * {@code app.calls.app.latest-version}) past; {@code appVersion} noma'lum bo'lsa {@code false}.
     */
    public record DeviceItem(Long id, UserRef user, String deviceUid, String model, String androidVersion,
                             String appVersion, boolean active, LocalDateTime createdAt, LocalDateTime lastSeenAt,
                             LocalDateTime lastSyncAt, LocalDateTime revokedAt, Permissions permissions,
                             boolean pushRegistered, String syncMode, LocalDateTime syncFrom,
                             LocalDateTime lastHeartbeatAt, boolean outdated) {
    }

    /**
     * {@code GET /api/calls/users} — "Xodim" filtri: faol qurilmasi yoki qo'ng'irog'i bor xodimlar.
     * {@code activeDevice} — hozir faol qurilmasi bor; {@code lastCallAt} — oxirgi qo'ng'irog'i (yo'q — null);
     * {@code active} — hisob faol.
     */
    public record CallUserItem(Long id, String name, String role, boolean active, boolean activeDevice,
                               LocalDateTime lastCallAt) {
    }

    /**
     * {@code GET app/version} — OCHIQ (tokensiz ham; token faqat {@link #device} uchun). {@code latest},
     * {@code minSupported}, {@code apkUrl} — eski maydonlar: {@code latest} — eng so'nggi faol relizning
     * {@code versionName} (reliz yo'q — {@code app.calls.app.*}); {@code minSupported} — {@code X-App-Version} bo'yicha
     * 426 chegarasi ({@code app.calls.app.min-supported-version}); {@code apkUrl} — {@code downloadUrl} (reliz yo'q —
     * {@code app.calls.app.apk-url}). Reliz maydonlari (V94; reliz yo'q — {@code null}): {@code downloadUrl} — to'liq
     * URL ({@code app.base-url} + {@code /api/calls/download/latest.apk}), {@code versionCode}, {@code versionName},
     * {@code minSupportedVersionCode} (ilova o'z versionCode'i bundan past bo'lsa majburiy yangilanadi),
     * {@code sha256} (yuklab olingan faylni tekshirish), {@code sizeBytes}, {@code notes}, {@code releasedAt}.
     * {@code device} — faqat yaroqli {@code X-Device-Token} kelganda (aks holda maydon yo'q).
     */
    public record VersionResponse(String latest, String minSupported, String apkUrl, String downloadUrl,
                                  Integer versionCode, String versionName, Integer minSupportedVersionCode,
                                  String sha256, Long sizeBytes, String notes, LocalDateTime releasedAt,
                                  @JsonInclude(value = JsonInclude.Include.NON_NULL) VersionDevice device) {
    }

    /**
     * {@code GET app/version} da yaroqli token bilan: {@code appVersion} — {@code X-App-Version} (yo'q bo'lsa qurilmaning
     * oxirgi ma'lum versiyasi); {@code updateAvailable} — eng so'nggi versiyadan past; {@code upgradeRequired} —
     * {@code app.calls.app.min-supported-version} dan past (boshqa yo'llarda 426 bo'ladi).
     */
    public record VersionDevice(Long deviceId, String appVersion, boolean updateAvailable, boolean upgradeRequired) {
    }

    // ── Ilova relizlari (SA, V94) ────────────────────────────────────────

    /**
     * {@code latest} — hozir ilovaga beriladigan reliz (faol, eng katta {@code versionCode}); {@code downloadUrl} —
     * ochiq havola faqat {@code latest} uchun ({@code /api/calls/download/latest.apk}), boshqalarida {@code null}.
     */
    public record ReleaseItem(Long id, int versionCode, String versionName, String sha256, long sizeBytes,
                              Integer minSupportedVersionCode, String notes, boolean active, boolean latest,
                              UserRef uploadedBy, LocalDateTime createdAt, String downloadUrl) {
    }

    /** {@code PATCH /api/calls/releases/{id}}: berilmagan maydon o'zgarmaydi. */
    public record ReleasePatchRequest(Boolean active, Integer minSupportedVersionCode) {
    }

    // ── Sinxron ──────────────────────────────────────────────────────────

    /**
     * @param key        qurilmadagi barqaror kalit (tavsiya: {@code CallLog._ID + ":" + DATE}), ≤ 100
     * @param direction  IN | OUT | MISSED | REJECTED
     * @param phone      telefondagi raqam (xom)
     * @param startedAt  boshlanish vaqti, zona bilan
     * @param durationSec suhbat davomiyligi, soniya (MISSED/REJECTED da 0)
     */
    public record SyncItem(String key, String direction, String phone, OffsetDateTime startedAt, Integer durationSec) {
    }

    public record SyncRequest(List<SyncItem> calls) {
    }

    /** {@code type}: LEAD | STUDENT | PARENT | UNKNOWN. */
    @JsonInclude(value = JsonInclude.Include.NON_NULL)
    public record ContactRef(String type, Long leadId, Long studentId, Long parentId, String name,
                             Boolean autoLeadCreated) {
    }

    /**
     * {@code status}: CREATED | DUPLICATE | SKIPPED | REJECTED. {@code reason}: SKIPPED — EXCLUDED | STAFF | NO_NUMBER |
     * TOO_OLD | BEFORE_SYNC_FROM | UNKNOWN_CONTACT (KNOWN_ONLY); REJECTED — xato kodi ({@code calls.sync.*}).
     */
    @JsonInclude(value = JsonInclude.Include.NON_NULL)
    public record SyncResult(String key, String status, Long callId, String reason, ContactRef contact) {
    }

    /**
     * Eski maydonlar ({@code created, duplicates, skipped, rejected, results}) — o'zgarmagan. Diagnostika hisoblagichlari:
     * {@code received} — partiyadagi elementlar; {@code saved} (= created), {@code duplicate} (= duplicates);
     * SKIPPED sabab bo'yicha — {@code skippedBeforeSyncFrom}, {@code skippedUnknown} (KNOWN_ONLY: UNKNOWN_CONTACT),
     * {@code skippedExcluded}, {@code skippedOther} (STAFF, NO_NUMBER, TOO_OLD); {@code errors} — REJECTED elementlar
     * ({@code key} + xato kodi). {@code received = saved + duplicate + skipped + errors.size()}.
     */
    public record SyncResponse(int created, int duplicates, int skipped, int rejected, List<SyncResult> results,
                               int received, int saved, int duplicate, int skippedBeforeSyncFrom, int skippedUnknown,
                               int skippedExcluded, int skippedOther, List<SyncError> errors) {
    }

    /** Rad etilgan element: {@code key} (yaroqsiz bo'lsa — kelgani yoki null) va {@code reason} — {@code calls.sync.*}. */
    public record SyncError(String key, String reason) {
    }

    // ── Yozuv ────────────────────────────────────────────────────────────

    public record RecordingInfo(Long callId, String mime, long sizeBytes, Integer durationSec, String sha256,
                                LocalDateTime uploadedAt, boolean duplicate) {
    }

    public record RecordingRef(boolean available, String mime, long sizeBytes, Integer durationSec,
                               LocalDateTime uploadedAt, LocalDateTime deletedAt) {
    }

    public record RecordingLink(String url, LocalDateTime expiresAt) {
    }

    // ── Kiruvchi qo'ng'iroq kartasi ──────────────────────────────────────

    public record GroupRef(Long id, String name) {
    }

    /** {@code debtAmount} — faqat SUPER_ADMIN / ADMIN, qolganlarga {@code null}. */
    public record StudentCard(Long id, String name, String status, List<GroupRef> groups, boolean debtor,
                              Long debtDays, BigDecimal debtAmount) {
    }

    public record LeadCard(Long id, String stageCode, String stageName, String source, UserRef owner,
                           LocalDateTime createdAt) {
    }

    public record LastCall(Long id, LocalDateTime startedAt, String direction, String resultCode, String note,
                           UserRef by) {
    }

    public record TaskRef(Long id, String title, LocalDateTime dueAt, UserRef assignee) {
    }

    /**
     * {@code type}: LEAD | STUDENT | PARENT | UNKNOWN. {@code restricted = true} — kontakt bor, lekin joriy xodimga
     * tafsiloti ko'rinmaydi (SALES_MANAGER va boshqa operatorning lidi): faqat {@code type}, {@code name},
     * {@code lead.owner}.
     */
    public record LookupResponse(String phone, String type, String name, boolean restricted, LeadCard lead,
                                 StudentCard student, List<StudentCard> children, Ref parent, LastCall lastCall,
                                 TaskRef openTask, String crmPath) {
    }

    // ── Natija ───────────────────────────────────────────────────────────

    public record NextTask(String title, LocalDateTime dueAt, String type, String comment, Boolean allDay,
                           Long assigneeId) {
    }

    /**
     * {@code resultCode}: TALKED | NO_ANSWER | CALLBACK | THINKING | TRIAL_BOOKED | REJECTED | OTHER (majburiy).
     * {@code leadStageId} — faqat lid qo'ng'irog'ida; {@code nextTask} — lid / o'quvchi / bog'lanmagan vazifa.
     */
    /**
     * {@code rejectReasonId} / {@code rejectComment} (V95) — IXTIYORIY: eski ilova versiyalari yubormaydi va
     * rad etish bosqichiga sababsiz o'tadi. Berilsa CRM qoidalari bilan tekshiriladi (nofaol — 400,
     * {@code requiresComment} — izoh yoki {@code note} majburiy).
     */
    public record ResultRequest(String resultCode, String note, Long leadStageId, NextTask nextTask,
                                Long rejectReasonId, String rejectComment) {
    }

    public record ResultResponse(CallItem call, boolean timelineWritten, boolean stageChanged, Long taskId) {
    }

    // ── CRM'dan qo'ng'iroq so'rovi ───────────────────────────────────────

    /** {@code userId} — kimning telefonida (faqat SA / ADMIN / SALES_HEAD boshqani tanlay oladi; standart — o'zi). */
    public record CreateRequest(String phone, Long leadId, Long studentId, Long userId) {
    }

    public record AckRequest(String status) {
    }

    public record RequestItem(Long id, Long userId, String phone, String status, Ref lead, Ref student,
                              String contactName, UserRef createdBy, LocalDateTime createdAt, LocalDateTime expiresAt,
                              LocalDateTime deliveredAt, LocalDateTime dialedAt, LocalDateTime closedAt) {
    }

    // ── Istisnolar ───────────────────────────────────────────────────────

    public record ExclusionItem(String phone, String label) {
    }

    public record ExclusionsRequest(List<ExclusionItem> items) {
    }

    // ── Ilova: qidiruv, o'z qo'ng'iroqlari, o'chirish ────────────────────

    /**
     * Terish ekrani qidiruvi ({@code GET app/search?q=}). {@code type}: LEAD | STUDENT | PARENT. {@code restricted}
     * — boshqa operatorning lidi (SALES_MANAGER): faqat {@code type}, {@code name}, {@code owner} (lookup bilan bir xil).
     * {@code subtitle} — lid bosqichi / o'quvchi holati / "ota-ona: farzand".
     */
    @JsonInclude(value = JsonInclude.Include.NON_NULL)
    public record SearchItem(String type, Long leadId, Long studentId, Long parentId, String name, String phone,
                             String subtitle, boolean restricted, UserRef owner) {
    }

    /**
     * {@code DELETE app/calls/{id}}: {@code leadDeleted} — qo'ng'iroq tufayli ochilgan avto-lid ham o'chdi;
     * aks holda {@code leadKeptReason}: NOT_AUTO_LEAD | HAS_ACTIVITY | xato kodi ({@code lead.delete.*}).
     */
    @JsonInclude(value = JsonInclude.Include.NON_NULL)
    public record DeleteCallResponse(Long callId, boolean recordingDeleted, Long leadId, boolean leadDeleted,
                                     String leadKeptReason) {
    }

    // ── CRM ro'yxati va statistika ───────────────────────────────────────

    public record CallItem(Long id, String direction, String phone, String phoneRaw, LocalDateTime startedAt,
                           int durationSec, UserRef user, String contactType, Ref lead, Ref student, Ref parent,
                           boolean autoLeadCreated, String resultCode, String note, UserRef resultBy,
                           LocalDateTime resultAt, RecordingRef recording) {
    }

    public record StatsRow(Long userId, String name, long total, long incoming, long outgoing, long missed,
                           long rejected, long talkSeconds, long missedNotCalledBack) {
    }

    public record StatsResponse(LocalDate from, LocalDate to, List<StatsRow> rows, StatsRow totals) {
    }
}
