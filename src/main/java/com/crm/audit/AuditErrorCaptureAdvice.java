package com.crm.audit;

import com.crm.dto.response.ApiResponse;
import com.crm.exception.ErrorResponse;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Xato javobining kodi va xabarini {@link HttpAuditFilter} uchun so'rov atributiga yozadi — javob tanasini
 * buferlamasdan (eksport / fayl oqimlari buzilmaydi). Faqat {@link ErrorResponse} ({@code code} bilan) va
 * {@code success = false} bo'lgan {@link ApiResponse}; tana o'zgarmaydi.
 */
@ControllerAdvice
public class AuditErrorCaptureAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        try {
            if (request instanceof ServletServerHttpRequest servlet) {
                if (body instanceof ErrorResponse e) {
                    String code = e.getCode();
                    String message = e.getMessage();
                    if (e.getValidationErrors() != null && !e.getValidationErrors().isEmpty()) {
                        // @Valid xatosi: kod yo'q — "validation" + maydon nomlari (qiymatlar emas)
                        if (code == null) {
                            code = "validation";
                        }
                        message = message + " " + new java.util.TreeSet<>(e.getValidationErrors().keySet());
                    }
                    servlet.getServletRequest().setAttribute(HttpAuditFilter.ERROR_ATTRIBUTE,
                        new HttpAuditFilter.CapturedError(code, message));
                } else if (body instanceof ApiResponse<?> a && !a.isSuccess()) {
                    servlet.getServletRequest().setAttribute(HttpAuditFilter.ERROR_ATTRIBUTE,
                        new HttpAuditFilter.CapturedError(null, a.getMessage()));
                }
            }
        } catch (RuntimeException ignored) {
            // Audit hech qachon javobni buzmaydi
        }
        return body;
    }
}
