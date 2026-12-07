package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.repository.TaskRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V95 TASK 3: kengaytirilgan filtr — ro'yxat, kanban hisoblagich/summalari va eksport bir xil filtr obyekti bilan,
 * har parametr alohida, kombinatsiyalar, {@code LeadScope} (SALES_MANAGER) bilan birga, kanban {@code stages[]},
 * eski parametrlar.
 */
class LeadExtendedFilterTest extends Phase5ItBase {

    @Autowired LeadRepository leadRepository;
    @Autowired LeadStageRepository stageRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired LeadRejectReasonRepository reasonRepository;
    @Autowired ObjectMapper objectMapper;

    private User admin;
    private User sm;
    private User other;
    private User creator;
    private LeadRejectReason reason;
    private Long l1;
    private Long l2;
    private Long l3;
    private Long l4;
    private Long l5;
    private Long l6;
    private LocalDateTime tomorrowNoon;

    @BeforeEach
    void setUp() {
        admin = newUser(UserRole.ADMIN);
        sm = newUser(UserRole.SALES_MANAGER);
        other = newUser(UserRole.SALES_MANAGER);
        creator = newUser(UserRole.SALES_HEAD);
        reason = inTx(() -> reasonRepository.save(LeadRejectReason.builder()
            .name("Filtr sababi " + System.nanoTime()).requiresComment(false).sortOrder(80).isActive(true).build()));

        l1 = lead("Ali Valiyev", "+998 90 111-22-33", "NEW", sm, admin, "INSTAGRAM", "ONLINE", "100000", "2026-10-01", null);
        l2 = lead("Bobur Karimov", "+998901234567", "CONTACTED", null, creator, "TELEGRAM", "OFFLINE", null, "2026-10-05", null);
        l3 = lead("Dilnoza", "+998935556677", "ONLINE_PAID", sm, admin, "instagram", null, "500000", "2026-10-10", null);
        l4 = lead("Egamberdi", "+998944445566", "REJECTED", sm, admin, "WEBSITE", "OFFLINE", null, "2026-10-12", reason);
        l5 = lead("Farrux", "+998977778899", "REJECTED", other, admin, "WEBSITE", "OFFLINE", null, "2026-10-14", null);
        l6 = lead("Gulnora", "+998998887766", "CONVERTED_OFFLINE", other, admin, "REFERRAL", "OFFLINE", "300000",
            "2026-10-15", null);

        LocalDateTime now = LocalDateTime.now();
        tomorrowNoon = now.toLocalDate().plusDays(1).atTime(12, 0);
        task(l1, sm, now.minusDays(2));                                   // OVERDUE
        task(l2, admin, now.toLocalDate().atTime(23, 59, 59));            // TODAY
        task(l3, sm, tomorrowNoon);                                       // TOMORROW
        task(l6, other, now.plusDays(10));                                // keyingi haftalar
        closedTask(l4, sm, now.plusHours(3));                             // yopiq vazifa — hisobga olinmaydi
    }

    private Long lead(String name, String phone, String status, User assignee, User createdBy, String source,
                      String format, String amount, String createdDate, LeadRejectReason rejectReason) {
        Long id = inTx(() -> leadRepository.save(Lead.builder().fullName(name).phone(phone).status(status)
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .createdBy(userRepository.findById(createdBy.getId()).orElseThrow())
            .source(source).format(format)
            .amount(amount != null ? new BigDecimal(amount) : null)
            .rejectReason(rejectReason != null ? reasonRepository.findById(rejectReason.getId()).orElseThrow() : null)
            .converted(false).build()).getId());
        jdbc.update("UPDATE leads SET created_at = ? WHERE id = ?", LocalDate.parse(createdDate).atTime(10, 0), id);
        return id;
    }

    private void task(Long leadId, User assignee, LocalDateTime due) {
        saveTask(leadId, assignee, due, TaskStatus.OPEN);
    }

    private void closedTask(Long leadId, User assignee, LocalDateTime due) {
        saveTask(leadId, assignee, due, TaskStatus.DONE);
    }

    private void saveTask(Long leadId, User assignee, LocalDateTime due, TaskStatus status) {
        inTx(() -> taskRepository.save(Task.builder().title("Filtr vazifa").dueAt(due).status(status)
            .assignedTo(userRepository.findById(assignee.getId()).orElseThrow())
            .createdBy(userRepository.findById(assignee.getId()).orElseThrow())
            .lead(leadRepository.findById(leadId).orElseThrow()).build()));
    }

    /** {@code GET /api/leads} — juft-juft parametrlar (bir nom takrorlansa — takrorlanuvchi parametr). */
    private List<Long> ids(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads").with(as(as)).param("size", "100");
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        JsonNode content = objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).at("/data/content");
        List<Long> out = new ArrayList<>();
        content.forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private Map<String, long[]> kanban(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads/kanban-stats").with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        JsonNode cols = objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).at("/data/columns");
        Map<String, long[]> out = new LinkedHashMap<>();
        cols.forEach(c -> out.put(c.get("status").asText(),
            new long[] {c.get("count").asLong(), c.get("totalAmount").decimalValue().longValue()}));
        return out;
    }

    private Map<String, String> exportRows(User as, String... params) throws Exception {
        MockHttpServletRequestBuilder req = get("/api/leads/export").with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        byte[] xlsx = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        Map<String, String> phoneToReason = new LinkedHashMap<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(8).getStringCellValue()).isEqualTo("Rad etish sababi");
            for (Row row : sheet) {
                if (row.getRowNum() > 0) {
                    phoneToReason.put(row.getCell(2).getStringCellValue(), row.getCell(8).getStringCellValue());
                }
            }
        }
        return phoneToReason;
    }

    // ── Har parametr ────────────────────────────────────────────────────

    @Test
    void stages_categories_sources() throws Exception {
        assertThat(ids(admin, "stages", "NEW", "stages", "CONTACTED")).containsExactlyInAnyOrder(l1, l2);
        assertThat(ids(admin, "stages", "new,contacted")).containsExactlyInAnyOrder(l1, l2);
        assertThat(ids(admin, "stages", "NO_SUCH")).isEmpty();

        assertThat(ids(admin, "categories", "WON")).containsExactlyInAnyOrder(l3, l6);
        assertThat(ids(admin, "categories", "lost")).containsExactlyInAnyOrder(l4, l5);
        assertThat(ids(admin, "categories", "ACTIVE", "categories", "WON")).containsExactlyInAnyOrder(l1, l2, l3, l6);
        assertThat(ids(admin, "categories", "OTHER")).isEmpty();
        mvc.perform(get("/api/leads").with(as(admin)).param("categories", "BAD"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.filter.invalid"));
        // stages ∩ categories
        assertThat(ids(admin, "stages", "NEW", "stages", "ONLINE_PAID", "categories", "WON")).containsExactly(l3);

        assertThat(ids(admin, "sources", "instagram")).containsExactlyInAnyOrder(l1, l3);
        assertThat(ids(admin, "sources", "INSTAGRAM", "sources", "TELEGRAM")).containsExactlyInAnyOrder(l1, l2, l3);
    }

    @Test
    void assignees_createdBy_createdRange_amount() throws Exception {
        assertThat(ids(admin, "assignees", String.valueOf(sm.getId()))).containsExactlyInAnyOrder(l1, l3, l4);
        assertThat(ids(admin, "assignees", "unassigned")).containsExactly(l2);
        assertThat(ids(admin, "assignees", String.valueOf(sm.getId()), "assignees", "unassigned"))
            .containsExactlyInAnyOrder(l1, l2, l3, l4);
        assertThat(ids(admin, "assignees", sm.getId() + "," + other.getId()))
            .containsExactlyInAnyOrder(l1, l3, l4, l5, l6);
        mvc.perform(get("/api/leads").with(as(admin)).param("assignees", "abc"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.filter.invalid"));

        assertThat(ids(admin, "createdBy", String.valueOf(creator.getId()))).containsExactly(l2);
        assertThat(ids(admin, "createdBy", String.valueOf(admin.getId()))).containsExactlyInAnyOrder(l1, l3, l4, l5, l6);

        assertThat(ids(admin, "createdFrom", "2026-10-05", "createdTo", "2026-10-10"))
            .containsExactlyInAnyOrder(l2, l3);
        assertThat(ids(admin, "createdFrom", "2026-10-14")).containsExactlyInAnyOrder(l5, l6);
        mvc.perform(get("/api/leads").with(as(admin)).param("createdFrom", "05.10.2026"))
            .andExpect(status().isBadRequest());

        assertThat(ids(admin, "amountMin", "100000")).containsExactlyInAnyOrder(l1, l3, l6);
        assertThat(ids(admin, "amountMax", "200000")).containsExactly(l1);
        assertThat(ids(admin, "amountMin", "200000", "amountMax", "400000")).containsExactly(l6);
        mvc.perform(get("/api/leads").with(as(admin)).param("amountMin", "ko'p"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.filter.invalid"));
    }

    @Test
    void tasks_allModes() throws Exception {
        assertThat(ids(admin, "tasks", "ANY")).containsExactlyInAnyOrder(l1, l2, l3, l6);
        assertThat(ids(admin, "tasks", "none")).as("yopiq vazifa ochiq hisoblanmaydi").containsExactlyInAnyOrder(l4, l5);
        assertThat(ids(admin, "tasks", "OVERDUE")).containsExactly(l1);
        assertThat(ids(admin, "tasks", "TODAY")).containsExactly(l2);
        assertThat(ids(admin, "tasks", "TOMORROW")).containsExactly(l3);
        LocalDateTime nextMonday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay();
        List<Long> week = new ArrayList<>(List.of(l2));
        if (tomorrowNoon.isBefore(nextMonday)) {
            week.add(l3);                                     // yakshanba bo'lmasa ertangi kun ham shu haftada
        }
        assertThat(ids(admin, "tasks", "THIS_WEEK")).containsExactlyInAnyOrderElementsOf(week);
        mvc.perform(get("/api/leads").with(as(admin)).param("tasks", "LATER"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.filter.invalid"));
    }

    @Test
    void phone_name_format_rejectReasons() throws Exception {
        assertThat(ids(admin, "phone", "1112233")).containsExactly(l1);          // formatlangan raqam
        assertThat(ids(admin, "phone", "111-22-33")).containsExactly(l1);
        assertThat(ids(admin, "phone", "90 123")).containsExactly(l2);
        assertThat(ids(admin, "name", "ALI")).containsExactly(l1);
        assertThat(ids(admin, "name", "o")).containsExactlyInAnyOrder(l2, l3, l6);
        assertThat(ids(admin, "name", "%")).isEmpty();                            // LIKE belgisi qochiriladi

        assertThat(ids(admin, "format", "online")).containsExactly(l1);
        assertThat(ids(admin, "format", "none")).containsExactly(l3);
        assertThat(ids(admin, "format", "ONLINE", "format", "none")).containsExactlyInAnyOrder(l1, l3);

        assertThat(ids(admin, "rejectReasons", String.valueOf(reason.getId()))).containsExactly(l4);
        assertThat(ids(admin, "rejectReasons", "none")).containsExactly(l5);
        assertThat(ids(admin, "rejectReasons", reason.getId() + ",none")).containsExactlyInAnyOrder(l4, l5);
    }

    // ── Kombinatsiyalar va doira ────────────────────────────────────────

    @Test
    void combinations_andLeadScope() throws Exception {
        assertThat(ids(admin, "categories", "ACTIVE", "sources", "TELEGRAM", "tasks", "TODAY")).containsExactly(l2);
        assertThat(ids(admin, "stages", "REJECTED", "assignees", String.valueOf(sm.getId()), "rejectReasons", "none"))
            .isEmpty();
        assertThat(ids(admin, "categories", "WON", "amountMin", "400000", "sources", "instagram")).containsExactly(l3);
        assertThat(ids(admin, "assignees", "unassigned", "createdBy", String.valueOf(creator.getId()),
            "phone", "4567", "name", "bobur", "format", "OFFLINE")).containsExactly(l2);

        // SALES_MANAGER — faqat o'z lidlari (l1, l3, l4), filtr doira ichida
        assertThat(ids(sm)).containsExactlyInAnyOrder(l1, l3, l4);
        assertThat(ids(sm, "categories", "LOST")).containsExactly(l4);
        assertThat(ids(sm, "rejectReasons", "none")).isEmpty();
        assertThat(ids(sm, "tasks", "ANY")).containsExactlyInAnyOrder(l1, l3);
        assertThat(ids(sm, "assignees", String.valueOf(other.getId()))).as("begona xodim — kesishma bo'sh").isEmpty();
        assertThat(ids(sm, "assignees", "unassigned")).isEmpty();
        assertThat(ids(sm, "sources", "INSTAGRAM", "amountMin", "1")).containsExactlyInAnyOrder(l1, l3);
    }

    @Test
    void legacyParams_stillWork() throws Exception {
        assertThat(ids(admin, "status", "NEW,CONTACTED")).containsExactlyInAnyOrder(l1, l2);
        assertThat(ids(admin, "status", "rejected")).containsExactlyInAnyOrder(l4, l5);
        Long newStage = stageRepository.findByCode("NEW").orElseThrow().getId();
        Long paidStage = stageRepository.findByCode("ONLINE_PAID").orElseThrow().getId();
        assertThat(ids(admin, "stageId", String.valueOf(newStage), "stageId", String.valueOf(paidStage)))
            .containsExactlyInAnyOrder(l1, l3);
        assertThat(ids(admin, "stageId", newStage + "," + paidStage)).containsExactlyInAnyOrder(l1, l3);
        assertThat(ids(admin, "search", "bobur")).containsExactly(l2);
        assertThat(ids(admin, "search", "+99893")).containsExactly(l3);
        assertThat(ids(admin, "source", "instagram,telegram")).containsExactlyInAnyOrder(l1, l2, l3);
        assertThat(ids(admin, "assignedUserId", String.valueOf(sm.getId()))).containsExactlyInAnyOrder(l1, l3, l4);
        assertThat(ids(admin, "unassigned", "true")).containsExactly(l2);
        assertThat(ids(admin, "fromDate", "2026-10-10", "toDate", "2026-10-12")).containsExactlyInAnyOrder(l3, l4);
        // Cheklangan foydalanuvchida eski assignedUserId tashlanadi — o'z lidlari (avvalgi xulq)
        assertThat(ids(sm, "assignedUserId", String.valueOf(other.getId()))).containsExactlyInAnyOrder(l1, l3, l4);
        // Eski + yangi — VA
        assertThat(ids(admin, "status", "NEW,CONTACTED", "sources", "TELEGRAM")).containsExactly(l2);
    }

    // ── Kanban va eksport ───────────────────────────────────────────────

    @Test
    void kanban_stagesRestrictColumns_countsAndSumsFollowFilter_andScope() throws Exception {
        Map<String, long[]> all = kanban(admin);
        assertThat(all.keySet()).contains("NEW", "CONTACTED", "ONLINE_PAID", "REJECTED", "CONVERTED_OFFLINE");
        assertThat(all.get("REJECTED")[0]).isEqualTo(2);

        Map<String, long[]> only = kanban(admin, "stages", "REJECTED", "stages", "NEW");
        assertThat(only.keySet()).as("faqat so'ralgan ustunlar, voronka tartibida").containsExactly("NEW", "REJECTED");
        assertThat(only.get("NEW")).containsExactly(1, 100000);
        assertThat(only.get("REJECTED")[0]).isEqualTo(2);

        Map<String, long[]> won = kanban(admin, "categories", "WON");
        assertThat(won.keySet()).containsExactlyInAnyOrder("ONLINE_PAID", "OFFLINE_PAID", "CONVERTED_ONLINE",
            "CONVERTED_OFFLINE");
        assertThat(won.get("ONLINE_PAID")).containsExactly(1, 500000);
        assertThat(won.get("CONVERTED_OFFLINE")).containsExactly(1, 300000);

        Map<String, long[]> insta = kanban(admin, "sources", "INSTAGRAM");
        assertThat(insta.get("NEW")).containsExactly(1, 100000);
        assertThat(insta.get("ONLINE_PAID")).containsExactly(1, 500000);
        assertThat(insta.get("REJECTED")[0]).isZero();

        Map<String, long[]> tasksNone = kanban(admin, "tasks", "NONE", "rejectReasons", "none");
        assertThat(tasksNone.get("REJECTED")[0]).isEqualTo(1);

        // Doira: sotuvchi faqat o'zinikini sanaydi
        Map<String, long[]> mine = kanban(sm, "categories", "LOST");
        assertThat(mine.keySet()).containsExactly("REJECTED");
        assertThat(mine.get("REJECTED")[0]).isEqualTo(1);

        // Ustun toifasi javobda
        mvc.perform(get("/api/leads/kanban-stats").with(as(admin)).param("stages", "REJECTED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns[0].category").value("LOST"));
    }

    @Test
    void export_sameFilter_andScope() throws Exception {
        Map<String, String> lost = exportRows(admin, "categories", "LOST");
        assertThat(lost.keySet()).containsExactlyInAnyOrder("+998944445566", "+998977778899");
        assertThat(lost.get("+998944445566")).isEqualTo(reason.getName());
        assertThat(lost.get("+998977778899")).isEmpty();

        assertThat(exportRows(admin, "tasks", "OVERDUE").keySet()).containsExactly("+998 90 111-22-33");
        assertThat(exportRows(sm, "sources", "WEBSITE").keySet()).containsExactly("+998944445566");
        // Eski operatorId ham ishlaydi
        assertThat(exportRows(admin, "operatorId", String.valueOf(other.getId())).keySet())
            .containsExactlyInAnyOrder("+998977778899", "+998998887766");
    }
}
