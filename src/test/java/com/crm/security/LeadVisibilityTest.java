package com.crm.security;

import com.crm.entity.Lead;
import com.crm.entity.Task;
import com.crm.entity.User;
import com.crm.entity.enums.TaskStatus;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRepository;
import com.crm.repository.TaskRepository;
import com.crm.service.LeadAccessService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TASK 1: sotuvchi (SALES_MANAGER) faqat o'z lidlarini ko'radi — backend darajasida, bitta qoida
 * ({@code LeadScope}). SA, ADMIN, SALES_HEAD — hammasi. Begona lid / vazifa — 404.
 * {@code app.leads.sales-see-unassigned = true} — biriktirilmaganlar ham.
 */
class LeadVisibilityTest extends Phase5ItBase {

    @Autowired LeadRepository leadRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired LeadAccessService leadAccessService;
    @Autowired ObjectMapper objectMapper;

    private User sa;
    private User admin;
    private User head;
    private User smA;
    private User smB;
    private Long leadA;
    private Long leadB;
    private Long leadFree;
    private Long taskA;
    private Long taskB;

    @BeforeEach
    void setUp() {
        sa = newUser(UserRole.SUPER_ADMIN);
        admin = newUser(UserRole.ADMIN);
        head = newUser(UserRole.SALES_HEAD);
        smA = newUser(UserRole.SALES_MANAGER);
        smB = newUser(UserRole.SALES_MANAGER);
        leadA = lead("Visib Alfa", "+998901110001", smA);
        leadB = lead("Visib Beta", "+998901110002", smB);
        leadFree = lead("Visib Erkin", "+998901110003", null);
        taskA = task("A vazifa", smA, leadA);
        taskB = task("B vazifa", smB, leadB);
    }

    @AfterEach
    void resetFlag() {
        ReflectionTestUtils.setField(leadAccessService, "salesSeeUnassigned", false);
    }

    private Long lead(String name, String phone, User assignee) {
        return inTx(() -> leadRepository.save(Lead.builder().fullName(name).phone(phone).status("NEW")
            .assignedUser(assignee != null ? userRepository.findById(assignee.getId()).orElseThrow() : null)
            .assignedAt(assignee != null ? LocalDateTime.now() : null)
            .converted(false).build()).getId());
    }

    private Long task(String title, User assignee, Long leadId) {
        return inTx(() -> taskRepository.save(Task.builder().title(title).dueAt(LocalDateTime.now().plusDays(1))
            .status(TaskStatus.OPEN)
            .assignedTo(userRepository.findById(assignee.getId()).orElseThrow())
            .createdBy(userRepository.findById(assignee.getId()).orElseThrow())
            .lead(leadRepository.findById(leadId).orElseThrow()).build()).getId());
    }

    private JsonNode data(User as, String url, String... params) throws Exception {
        var req = get(url).with(as(as));
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        return objectMapper.readTree(mvc.perform(req).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString()).get("data");
    }

    private List<Long> listIds(User as) throws Exception {
        List<Long> ids = new ArrayList<>();
        data(as, "/api/leads", "size", "100").get("content").forEach(n -> ids.add(n.get("id").asLong()));
        return ids;
    }

    private long kanbanTotal(User as) throws Exception {
        long sum = 0;
        for (JsonNode c : data(as, "/api/leads/kanban-stats").get("columns")) {
            sum += c.get("count").asLong();
        }
        return sum;
    }

    /** Eksport faylidagi telefonlar (1-qator sarlavha). */
    private List<String> exportPhones(User as) throws Exception {
        byte[] xlsx = mvc.perform(get("/api/leads/export").with(as(as)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        List<String> phones = new ArrayList<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            for (Row row : sheet) {
                if (row.getRowNum() > 0) {
                    phones.add(row.getCell(2).getStringCellValue());
                }
            }
        }
        return phones;
    }

    private List<Long> searchLeadIds(User as, String q) throws Exception {
        JsonNode leads = data(as, "/api/search", "q", q).get("leads");
        List<Long> ids = new ArrayList<>();
        if (leads != null) {
            leads.forEach(n -> ids.add(n.get("id").asLong()));
        }
        return ids;
    }

    @Test
    void fullAccessRoles_seeEverything() throws Exception {
        for (User u : List.of(sa, admin, head)) {
            assertThat(listIds(u)).containsExactlyInAnyOrder(leadA, leadB, leadFree);
            assertThat(kanbanTotal(u)).isEqualTo(3);
            mvc.perform(get("/api/leads/" + leadB).with(as(u))).andExpect(status().isOk());
            mvc.perform(get("/api/leads/" + leadFree).with(as(u))).andExpect(status().isOk());
            assertThat(searchLeadIds(u, "Visib")).containsExactlyInAnyOrder(leadA, leadB, leadFree);
            assertThat(exportPhones(u)).containsExactlyInAnyOrder("+998901110001", "+998901110002", "+998901110003");
            mvc.perform(get("/api/tasks/" + taskB).with(as(u))).andExpect(status().isOk());
            mvc.perform(get("/api/tasks").with(as(u))).andExpect(jsonPath("$.data.totalElements").value(2));
        }
    }

    @Test
    void salesManager_seesOnlyOwnLeads_everywhere() throws Exception {
        // Ro'yxat / kanban (so'rovdagi assignedUserId e'tiborga olinmaydi) / ustun summasi
        assertThat(listIds(smA)).containsExactly(leadA);
        assertThat(data(smA, "/api/leads", "assignedUserId", smB.getId().toString()).get("totalElements").asLong())
            .isEqualTo(1);
        assertThat(data(smA, "/api/leads", "unassigned", "true").get("content").get(0).get("id").asLong())
            .isEqualTo(leadA);
        assertThat(kanbanTotal(smA)).isEqualTo(1);
        assertThat(data(smA, "/api/leads/kanban-stats").get("unassigned").get("count").asLong()).isZero();
        assertThat(data(smA, "/api/leads/stats/without-task").get("total").asLong()).isZero();   // A ning vazifasi bor

        // Karta va unga bog'liq hammasi — begona / biriktirilmagan: 404
        mvc.perform(get("/api/leads/" + leadA).with(as(smA))).andExpect(status().isOk());
        for (Long foreign : List.of(leadB, leadFree)) {
            mvc.perform(get("/api/leads/" + foreign).with(as(smA))).andExpect(status().isNotFound());
            mvc.perform(get("/api/leads/" + foreign + "/timeline").with(as(smA))).andExpect(status().isNotFound());
            mvc.perform(get("/api/leads/" + foreign + "/tasks").with(as(smA))).andExpect(status().isNotFound());
            mvc.perform(get("/api/leads/" + foreign + "/history").with(as(smA))).andExpect(status().isNotFound());
            mvc.perform(get("/api/leads/" + foreign + "/notes").with(as(smA))).andExpect(status().isNotFound());
            mvc.perform(get("/api/leads/" + foreign + "/calls").with(as(smA))).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/leads/999999").with(as(smA))).andExpect(status().isNotFound());

        // Global qidiruv (Ctrl K) va eksport
        assertThat(searchLeadIds(smA, "Visib")).containsExactly(leadA);
        assertThat(searchLeadIds(smA, "+99890111000")).containsExactly(leadA);
        assertThat(exportPhones(smA)).containsExactly("+998901110001");
        // operatorId bilan ham begonasi chiqmaydi
        byte[] other = mvc.perform(get("/api/leads/export").param("operatorId", smB.getId().toString()).with(as(smA)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(other))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(1);
            assertThat(wb.getSheetAt(0).getRow(1).getCell(2).getStringCellValue()).isEqualTo("+998901110001");
        }

        // Vazifalar: faqat o'ziga biriktirilganlar; begonasi — 404
        mvc.perform(get("/api/tasks").with(as(smA)))
            .andExpect(jsonPath("$.data.totalElements").value(1))
            .andExpect(jsonPath("$.data.content[0].id").value(taskA.intValue()));
        mvc.perform(get("/api/tasks").param("assignedTo", smB.getId().toString()).with(as(smA)))
            .andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get("/api/tasks/" + taskA).with(as(smA))).andExpect(status().isOk());
        mvc.perform(get("/api/tasks/" + taskB).with(as(smA))).andExpect(status().isNotFound());

        // Lid statistikasi (butun baza) — avvalgidek yopiq
        mvc.perform(get("/api/leads/stats").with(as(smA))).andExpect(status().isForbidden());
    }

    @Test
    void otherRoles_unchanged() throws Exception {
        User teacher = newUser(UserRole.TEACHER);
        User accountant = newUser(UserRole.ACCOUNTANT);
        for (User u : List.of(teacher, accountant)) {
            mvc.perform(get("/api/leads").with(as(u))).andExpect(status().isForbidden());
            mvc.perform(get("/api/leads/" + leadA).with(as(u))).andExpect(status().isForbidden());
            mvc.perform(get("/api/tasks").with(as(u))).andExpect(status().isForbidden());
            // Global qidiruv ishlaydi, lekin "leads" kaliti yo'q
            mvc.perform(get("/api/search").param("q", "Visib").with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.leads").doesNotExist());
        }
    }

    @Test
    void salesSeeUnassigned_flag_addsUnassignedLeads() throws Exception {
        ReflectionTestUtils.setField(leadAccessService, "salesSeeUnassigned", true);

        assertThat(listIds(smA)).containsExactlyInAnyOrder(leadA, leadFree);
        assertThat(kanbanTotal(smA)).isEqualTo(2);
        assertThat(data(smA, "/api/leads/kanban-stats").get("unassigned").get("count").asLong()).isEqualTo(1);
        // unassigned=true — doira ichida faqat biriktirilmaganlar
        assertThat(data(smA, "/api/leads", "unassigned", "true").get("content").get(0).get("id").asLong())
            .isEqualTo(leadFree);
        mvc.perform(get("/api/leads/" + leadFree).with(as(smA))).andExpect(status().isOk());
        mvc.perform(get("/api/leads/" + leadB).with(as(smA))).andExpect(status().isNotFound());
        assertThat(searchLeadIds(smA, "Visib")).containsExactlyInAnyOrder(leadA, leadFree);
        assertThat(exportPhones(smA)).containsExactlyInAnyOrder("+998901110001", "+998901110003");
    }
}
