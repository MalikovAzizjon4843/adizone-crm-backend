package com.crm.calls;

import com.crm.entity.Lead;
import com.crm.entity.LeadPipeline;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadPipelineRepository;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.service.LeadStageService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V102: {@code GET /api/calls/app/lead-reject-reasons} — ixtiyoriy {@code leadId} yoki {@code pipelineId}; parametrsiz
 * (eski ilova) — faqat default (Sotuv) voronka sabablari va voronkasizlar, HR sabablari chiqmaydi.
 */
class CallAppRejectReasonsPipelineTest extends CallsItBase {

    @Autowired private LeadRejectReasonRepository reasonRepository;
    @Autowired private LeadPipelineRepository pipelineRepository;
    @Autowired private LeadStageService leadStageService;

    private Long salesId;
    private Long hrId;

    @BeforeEach
    void setUp() {
        leadStageService.invalidate();
        salesId = pipelineRepository.findByCode(LeadPipeline.SALES).orElseThrow().getId();
        hrId = pipelineRepository.findByCode(LeadPipeline.HR).orElseThrow().getId();
    }

    private Long reason(String name, Long pipelineId) {
        return inTx(() -> reasonRepository.save(LeadRejectReason.builder()
            .name(name + " " + System.nanoTime()).requiresComment(false).sortOrder(60).isActive(true)
            .pipelineId(pipelineId).build()).getId());
    }

    private List<Long> ids(String token, String... params) throws Exception {
        var req = device(get("/api/calls/app/lead-reject-reasons"), token);
        for (int i = 0; i + 1 < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        String body = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Number> raw = JsonPath.read(body, "$.data[*].id");
        return raw.stream().map(Number::longValue).toList();
    }

    @Test
    void reasons_defaultPipelineWithoutParams_byPipelineOrLead() throws Exception {
        String token = register(staff(UserRole.SALES_MANAGER));
        Long sales = reason("Ilova sotuv", salesId);
        Long hr = reason("Ilova HR", hrId);
        Long common = reason("Ilova umumiy", null);

        // Eski ilova (parametrsiz) — default voronka + voronkasizlar, HR yo'q
        assertThat(ids(token)).contains(sales, common).doesNotContain(hr);
        // Voronka — id yoki kod (registrsiz)
        assertThat(ids(token, "pipelineId", "hr")).contains(hr, common).doesNotContain(sales);
        assertThat(ids(token, "pipelineId", salesId.toString())).contains(sales, common).doesNotContain(hr);
        // Lid — bosqichi voronkasi
        Long vacancy = inTx(() -> leadRepository.save(Lead.builder().fullName("Nomzod").phone(phone())
            .source("WEBSITE").status("VAKANSIYA").converted(false).build()).getId());
        Long sale = lead("Mijoz", phone(), null);
        assertThat(ids(token, "leadId", vacancy.toString())).contains(hr, common).doesNotContain(sales);
        assertThat(ids(token, "leadId", sale.toString())).contains(sales, common).doesNotContain(hr);
        // leadId ustun (pipelineId e'tiborsiz)
        assertThat(ids(token, "leadId", vacancy.toString(), "pipelineId", "sales")).contains(hr).doesNotContain(sales);

        mvc.perform(device(get("/api/calls/app/lead-reject-reasons"), token).param("pipelineId", "nope"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadPipeline.notFound"));
        mvc.perform(device(get("/api/calls/app/lead-reject-reasons"), token).param("leadId", "99999999"))
            .andExpect(status().isNotFound());
        // Tokensiz — 401 (avvalgidek)
        mvc.perform(get("/api/calls/app/lead-reject-reasons")).andExpect(status().isUnauthorized());
    }
}
