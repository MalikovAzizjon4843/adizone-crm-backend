package com.crm.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code audit_logs.request_summary}: maskalash, fayllar, xato, 2 KB chegarasi. */
class RequestSummariesTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode build(Map<String, String[]> params, String body, String contentType,
                           List<RequestSummaries.FilePart> files, RequestSummaries.ErrorInfo error, int max)
            throws Exception {
        String json = RequestSummaries.build(mapper, params,
            body != null ? body.getBytes(StandardCharsets.UTF_8) : null, false, contentType, files, error, max);
        assertThat(json).isNotNull();
        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(max);
        return mapper.readTree(json);
    }

    @Test
    void sensitiveKeys_masked_nested_andByValue() throws Exception {
        String body = """
            {"username":"ali","password":"Secret-123","newPin":"1234","code":"778899","smsCode":"5555",
             "card":{"cardNumber":"8600123412341234","cvv":"123","amount":5000},
             "passport":"AA1234567","refreshToken":"abc","note":"Bearer xyz.abc","stageCode":"NEW",
             "pinned":true,"cardAmount":1000,"jwt":"eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig-sig-sig"}
            """;
        JsonNode b = build(Map.of("token", new String[]{"t"}), body, "application/json", null, null, 2048);
        JsonNode n = b.get("body");
        assertThat(n.get("username").asText()).isEqualTo("ali");
        for (String k : List.of("password", "newPin", "code", "smsCode", "passport", "refreshToken", "card")) {
            assertThat(n.get(k).asText()).as(k).isEqualTo(RequestSummaries.MASK);
        }
        assertThat(n.get("note").asText()).isEqualTo(RequestSummaries.MASK);   // Bearer qiymat
        assertThat(n.get("jwt").asText()).isEqualTo(RequestSummaries.MASK);    // JWT qiymat
        assertThat(n.get("stageCode").asText()).isEqualTo("NEW");              // domen kodi — ochiq
        assertThat(n.get("pinned").asBoolean()).isTrue();
        assertThat(n.get("cardAmount").asInt()).isEqualTo(1000);
        assertThat(b.get("params").get("token").asText()).isEqualTo(RequestSummaries.MASK);
        assertThat(b.toString()).doesNotContain("Secret-123", "8600123412341234", "778899", "AA1234567");
    }

    @Test
    void files_onlyNameAndSize_errorIncluded() throws Exception {
        JsonNode b = build(null, null, "multipart/form-data; boundary=x",
            List.of(new RequestSummaries.FilePart("file", "chek.pdf", 12345L)),
            new RequestSummaries.ErrorInfo(400, "VALIDATION_ERROR", "Xato"), 2048);
        assertThat(b.get("files").get(0).get("name").asText()).isEqualTo("chek.pdf");
        assertThat(b.get("files").get(0).get("size").asLong()).isEqualTo(12345L);
        assertThat(b.get("error").get("status").asInt()).isEqualTo(400);
        assertThat(b.get("error").get("code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(b.has("body")).isFalse();
    }

    @Test
    void largeBody_shrunkUnderLimit_keysKept() throws Exception {
        Map<String, Object> big = new LinkedHashMap<>();
        for (int i = 0; i < 80; i++) {
            big.put("field" + i, "x".repeat(300));
        }
        big.put("password", "p");
        JsonNode b = build(null, mapper.writeValueAsString(big), "application/json", null, null, 2048);
        assertThat(b.toString()).doesNotContain("\"p\"");
        assertThat(b.toString()).contains("field0");
    }

    @Test
    void nothingToRecord_null() {
        assertThat(RequestSummaries.build(mapper, null, null, false, null, null, null, 2048)).isNull();
    }

    @Test
    void sensitiveKeyRules() {
        assertThat(RequestSummaries.isSensitiveKey("new_password")).isTrue();
        assertThat(RequestSummaries.isSensitiveKey("X-Api-Key")).isTrue();
        assertThat(RequestSummaries.isSensitiveKey("Authorization")).isTrue();
        assertThat(RequestSummaries.isSensitiveKey("otp")).isTrue();
        assertThat(RequestSummaries.isSensitiveKey("pinfl")).isTrue();
        assertThat(RequestSummaries.isSensitiveKey("categoryCode")).isFalse();
        assertThat(RequestSummaries.isSensitiveKey("amount")).isFalse();
    }
}
