package com.crm.calls;

import com.crm.entity.Lead;
import com.crm.entity.LeadRejectReason;
import com.crm.entity.LeadStatusHistory;
import com.crm.entity.User;
import com.crm.entity.enums.UserRole;
import com.crm.repository.LeadRejectReasonRepository;
import com.crm.repository.LeadStageRepository;
import com.crm.repository.LeadStatusHistoryRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V95: qo'ng'iroqlar ilovasi natijasida {@code rejectReasonId} IXTIYORIY — eski ilova versiyalari sababsiz rad etadi;
 * berilsa CRM qoidalari (nofaol — 400, {@code requiresComment} — izoh yoki qo'ng'iroq izohi).
 */
class CallResultRejectReasonTest extends CallsItBase {

    @Autowired private LeadStageRepository stageRepository;
    @Autowired private LeadRejectReasonRepository reasonRepository;
    @Autowired private LeadStatusHistoryRepository historyRepository;

    private org.springframework.test.web.servlet.ResultActions result(String token, Long callId, String json)
            throws Exception {
        return mvc.perform(device(patch("/api/calls/app/calls/" + callId + "/result"), token)
            .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private LeadRejectReason reason(boolean requiresComment, boolean active) {
        return inTx(() -> reasonRepository.save(LeadRejectReason.builder()
            .name("Ilova sababi " + System.nanoTime()).requiresComment(requiresComment)
            .sortOrder(50).isActive(active).build()));
    }

    private Long leadCall(String token) throws Exception {
        String body = syncOk(token, item("c" + System.nanoTime(), "IN", phone(), 10, 60));
        return callId(body, 0);
    }

    private Long leadOf(String token, Long callId) {
        return inTx(() -> callRepository.findById(callId).orElseThrow().getLeadId());
    }

    @Test
    void reject_withoutReason_fromOldApp_passes_andReasonOptionalButValidated() throws Exception {
        User sm = staff(UserRole.SALES_MANAGER);
        String token = register(sm);
        Long rejected = inTx(() -> stageRepository.findByCode("REJECTED").orElseThrow().getId());

        // 1) Eski ilova: sababsiz — o'tadi, sabab null
        Long call1 = leadCall(token);
        Long lead1 = leadOf(token, call1);
        result(token, call1, "{\"resultCode\":\"REJECTED\",\"note\":\"Qiziqmaydi\",\"leadStageId\":" + rejected + "}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.stageChanged").value(true));
        Lead l1 = inTx(() -> leadRepository.findById(lead1).orElseThrow());
        assertThat(l1.getStatus()).isEqualTo("REJECTED");
        assertThat(l1.getRejectReason()).isNull();
        assertThat(l1.getRejectComment()).as("sababsiz — qo'ng'iroq izohi rad etish izohiga ko'chirilmaydi").isNull();

        // 2) Yangi ilova: nofaol sabab — 400, lid tegilmaydi
        LeadRejectReason inactive = reason(false, false);
        Long call2 = leadCall(token);
        Long lead2 = leadOf(token, call2);
        result(token, call2, "{\"resultCode\":\"REJECTED\",\"leadStageId\":" + rejected
                + ",\"rejectReasonId\":" + inactive.getId() + "}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("leadRejectReason.inactive"));
        assertThat(inTx(() -> leadRepository.findById(lead2).orElseThrow().getStatus())).isNotEqualTo("REJECTED");

        // 3) requiresComment: izoh yo'q, note yo'q — 400; note bor — note izoh bo'ladi
        LeadRejectReason needsComment = reason(true, true);
        result(token, call2, "{\"resultCode\":\"REJECTED\",\"leadStageId\":" + rejected
                + ",\"rejectReasonId\":" + needsComment.getId() + "}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("lead.rejectComment.required"));
        result(token, call2, "{\"resultCode\":\"REJECTED\",\"note\":\"Chilonzordan uzoq\",\"leadStageId\":" + rejected
                + ",\"rejectReasonId\":" + needsComment.getId() + "}")
            .andExpect(status().isOk());
        Lead l2 = inTx(() -> leadRepository.findById(lead2).orElseThrow());
        assertThat(l2.getStatus()).isEqualTo("REJECTED");
        assertThat(inTx(() -> leadRepository.findById(lead2).orElseThrow().getRejectReason().getId()))
            .isEqualTo(needsComment.getId());
        assertThat(l2.getRejectComment()).isEqualTo("Chilonzordan uzoq");
        List<LeadStatusHistory> history = inTx(() -> historyRepository.findByLead_IdOrderByChangedAtDesc(lead2));
        assertThat(history.get(0).getToStatus()).isEqualTo("REJECTED");
        assertThat(inTx(() -> historyRepository.findByLead_IdOrderByChangedAtDesc(lead2).get(0)
            .getRejectReason().getId())).isEqualTo(needsComment.getId());

        // 4) Ilova uchun faol sabablar ro'yxati — nofaol ko'rinmaydi
        String body = mvc.perform(device(get("/api/calls/app/lead-reject-reasons"), token))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Number> ids = JsonPath.read(body, "$.data[*].id");
        assertThat(ids.stream().map(Number::longValue).toList())
            .contains(needsComment.getId()).doesNotContain(inactive.getId());
    }
}
