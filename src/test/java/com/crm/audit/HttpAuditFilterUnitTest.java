package com.crm.audit;

import com.crm.entity.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Filtrning o'zi (Spring kontekstisiz): audit xatosi so'rovni buzmaydi, istisnolar, GET'lar. */
class HttpAuditFilterUnitTest {

    private final AuditProperties properties = new AuditProperties();
    private final AuditRecorder recorder = mock(AuditRecorder.class);
    private final HttpAuditFilter filter = new HttpAuditFilter(properties, recorder, new ObjectMapper());

    private static MockHttpServletRequest post(String uri, String json) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", uri);
        r.setContentType("application/json");
        r.setContent(json.getBytes(StandardCharsets.UTF_8));
        return r;
    }

    @Test
    void recorderThrows_requestStillSucceeds() throws Exception {
        doThrow(new IllegalStateException("db down")).when(recorder).record(any());
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) throws java.io.IOException {
                req.getInputStream().readAllBytes();
                res.setStatus(201);
                res.getWriter().write("{\"success\":true}");
            }
        });

        filter.doFilter(post("/api/classrooms", "{\"roomNumber\":\"A1\",\"password\":\"x\"}"), response, chain);

        assertThat(response.getStatus()).isEqualTo(201);
        assertThat(response.getContentAsString()).contains("success");
        verify(recorder).record(any());
    }

    @Test
    void writesHttpRow_bodyMasked_scopeClosed() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) throws java.io.IOException {
                req.getInputStream().readAllBytes();
                res.setStatus(200);
            }
        });
        filter.doFilter(post("/api/classrooms", "{\"roomNumber\":\"A1\",\"password\":\"Secret-1\"}"), response, chain);

        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(recorder).record(row.capture());
        assertThat(row.getValue().getSource()).isEqualTo(AuditSource.HTTP);
        assertThat(row.getValue().getAction()).isEqualTo(AuditAction.CREATE);
        assertThat(row.getValue().getPath()).isEqualTo("/api/classrooms");
        assertThat(row.getValue().getSuccess()).isTrue();
        assertThat(row.getValue().getRequestSummary()).contains("A1").contains("***").doesNotContain("Secret-1");
        assertThat(HttpAuditScope.current()).isNull();
    }

    @Test
    void handlerThrows_recordedAsFailure_exceptionPropagates() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) {
                throw new IllegalStateException("boom");
            }
        });
        try {
            filter.doFilter(post("/api/classrooms", "{}"), response, chain);
        } catch (IllegalStateException expected) {
            // so'rov xatosi o'zgarishsiz yuqoriga
        }
        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(recorder).record(row.capture());
        assertThat(row.getValue().getSuccess()).isFalse();
        assertThat(row.getValue().getStatusCode()).isEqualTo(500);
        assertThat(row.getValue().getRequestSummary()).contains("IllegalStateException");
    }

    @Test
    void excludedAndPlainGet_notFiltered() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(post("/api/auth/refresh", "{\"refreshToken\":\"x\"}"), new MockHttpServletResponse(), chain);
        filter.doFilter(new MockHttpServletRequest("GET", "/api/students"), new MockHttpServletResponse(),
            new MockFilterChain());
        filter.doFilter(post("/api/calls/app/heartbeat", "{}"), new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(new MockHttpServletRequest("GET", "/api/files/a.png"), new MockHttpServletResponse(),
            new MockFilterChain());
        verify(recorder, never()).record(any());
    }

    @Test
    void unauthorized401_notRecorded_exportGetRecorded() throws Exception {
        MockFilterChain unauthorized = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) {
                res.setStatus(401);
            }
        });
        filter.doFilter(post("/api/classrooms", "{}"), new MockHttpServletResponse(), unauthorized);
        verify(recorder, never()).record(any());

        filter.doFilter(new MockHttpServletRequest("GET", "/api/students/export"), new MockHttpServletResponse(),
            new MockFilterChain());
        ArgumentCaptor<AuditLog> row = ArgumentCaptor.forClass(AuditLog.class);
        verify(recorder).record(row.capture());
        assertThat(row.getValue().getAction()).isEqualTo(AuditAction.EXPORT);
        assertThat(row.getValue().getModule()).isEqualTo("students");
    }

    @Test
    void recordedDirectly_noSecondRow_unlessFailed() throws Exception {
        MockFilterChain ok = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) {
                HttpAuditScope.markRecordedDirectly();     // LEAD_DELETED kabi — shu tranzaksiyada saqlangan
                res.setStatus(200);
            }
        });
        filter.doFilter(new MockHttpServletRequest("DELETE", "/api/leads/5"), new MockHttpServletResponse(), ok);
        verify(recorder, never()).record(any());

        MockFilterChain failed = new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                                   jakarta.servlet.http.HttpServletResponse res) {
                HttpAuditScope.markRecordedDirectly();     // keyin rollback — o'z yozuvi ham yo'q
                res.setStatus(409);
            }
        });
        filter.doFilter(new MockHttpServletRequest("DELETE", "/api/leads/6"), new MockHttpServletResponse(), failed);
        verify(recorder).record(any());
        HttpAuditScope.markRecordedDirectly();             // scope yo'q — xatosiz, hech narsa qilmaydi
        assertThat(HttpAuditScope.current()).isNull();
    }

    @Test
    void disabled_nothingRecorded() throws Exception {
        properties.setHttpEnabled(false);
        filter.doFilter(post("/api/classrooms", "{}"), new MockHttpServletResponse(), new MockFilterChain());
        verify(recorder, never()).record(any());
    }
}
