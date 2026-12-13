package com.crm.audit;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** HTTP so'rov → modul / amal / obyekt (V99 HTTP audit qatlami). */
class HttpAuditClassifierTest {

    private static HttpAuditClassifier.Classification c(String method, String pattern, String uri,
                                                        Map<String, String> vars) {
        return HttpAuditClassifier.classify(method, pattern, uri, vars, false);
    }

    @Test
    void pattern_regexStripped_lastNumericVarIsEntity() {
        var r = c("DELETE", "/api/students/{id:\\d+}/groups/{enrollmentId}",
            "/api/students/7/groups/42", Map.of("id", "7", "enrollmentId", "42"));
        assertThat(r.path()).isEqualTo("/api/students/{id}/groups/{enrollmentId}");
        assertThat(r.module()).isEqualTo("students");
        assertThat(r.action()).isEqualTo(AuditAction.DELETE);
        assertThat(r.entityType()).isEqualTo("StudentGroup");
        assertThat(r.entityId()).isEqualTo(42L);
    }

    @Test
    void postCollection_isCreate_withEntityFromSegment() {
        var r = c("POST", "/api/cash-registers", "/api/cash-registers", Map.of());
        assertThat(r.action()).isEqualTo(AuditAction.CREATE);
        assertThat(r.entityType()).isEqualTo("CashRegister");
        assertThat(r.entityId()).isNull();
        assertThat(r.module()).isEqualTo("cash");
    }

    @Test
    void postVerb_isOther_putIsUpdate() {
        assertThat(c("POST", "/api/payments/{id}/cancel", "/api/payments/5/cancel", Map.of("id", "5")).action())
            .isEqualTo(HttpAuditClassifier.OTHER);
        var put = c("PUT", "/api/groups/{id}", "/api/groups/9", Map.of("id", "9"));
        assertThat(put.action()).isEqualTo(AuditAction.UPDATE);
        assertThat(put.entityType()).isEqualTo("Group");
        assertThat(put.module()).isEqualTo("groups");
    }

    @Test
    void login_andExport() {
        assertThat(c("POST", "/api/auth/login", "/api/auth/login", null).action()).isEqualTo(AuditAction.LOGIN);
        var exp = HttpAuditClassifier.classify("GET", "/api/students/export", "/api/students/export", null, true);
        assertThat(exp.action()).isEqualTo(AuditAction.EXPORT);
        assertThat(exp.module()).isEqualTo("students");
    }

    @Test
    void noHandler_templateFromUri_hidesIdsAndTokens() {
        var r = c("POST", null, "/api/leads/123/notes/abcdef0123456789abcdef0123456789", null);
        assertThat(r.path()).isEqualTo("/api/leads/{id}/notes/{key}");
        assertThat(r.module()).isEqualTo("leads");
        assertThat(r.entityId()).isEqualTo(123L);
    }

    @Test
    void normalizePattern_nestedBraces() {
        assertThat(HttpAuditClassifier.normalizePattern("/api/x/{date:\\d{4}-\\d{2}}/y"))
            .isEqualTo("/api/x/{date}/y");
    }
}
