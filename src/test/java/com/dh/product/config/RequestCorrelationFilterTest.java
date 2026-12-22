package com.dh.product.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestCorrelationFilterTest {

    private final RequestCorrelationFilter filter = new RequestCorrelationFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void 전달된_상관ID와_사용자ID를_MDC에_채우고_종료후_외부_OTel_키는_유지한다() throws Exception {
        MDC.put("trace_id", "0123456789abcdef0123456789abcdef");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/products");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "gw-req-prod-01");
        request.addHeader(RequestCorrelationFilter.USER_ID_HEADER, "sub-member-200");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenRequestId = new AtomicReference<>();
        AtomicReference<String> seenUserId = new AtomicReference<>();
        AtomicReference<String> seenTraceId = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            seenRequestId.set(MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID));
            seenUserId.set(MDC.get(RequestCorrelationFilter.MDC_USER_ID));
            seenTraceId.set(MDC.get("trace_id"));
        });

        assertThat(seenRequestId.get()).isEqualTo("gw-req-prod-01");
        assertThat(seenUserId.get()).isEqualTo("sub-member-200");
        assertThat(seenTraceId.get()).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER)).isEqualTo("gw-req-prod-01");
        assertThat(request.getAttribute(RequestCorrelationFilter.MDC_REQUEST_ID)).isEqualTo("gw-req-prod-01");

        assertThat(MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID)).isNull();
        assertThat(MDC.get(RequestCorrelationFilter.MDC_USER_ID)).isNull();
        assertThat(MDC.get("trace_id")).isEqualTo("0123456789abcdef0123456789abcdef");
    }

    @Test
    void 요청ID가_없거나_형식이_잘못되면_새_UUID를_발급한다() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/products");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "bad\r\nid");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenRequestId = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) -> seenRequestId.set(MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID)));

        assertThat(seenRequestId.get()).matches("^[0-9a-f-]{36}$");
        assertThat(response.getHeader(RequestCorrelationFilter.REQUEST_ID_HEADER)).isEqualTo(seenRequestId.get());
    }

    @Test
    void 다운스트림_예외가_발생해도_MDC를_반드시_정리한다() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/cart/items");
        request.addHeader(RequestCorrelationFilter.REQUEST_ID_HEADER, "req-err-prod");
        request.addHeader(RequestCorrelationFilter.USER_ID_HEADER, "sub-err-prod");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID)).isNull();
        assertThat(MDC.get(RequestCorrelationFilter.MDC_USER_ID)).isNull();
    }

    @Test
    void 제어문자가_섞인_userId는_MDC에_넣지_않는다() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/wishlists");
        request.addHeader(RequestCorrelationFilter.USER_ID_HEADER, "bad\nuser");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> seenUserId = new AtomicReference<>("unset");
        filter.doFilter(request, response, (req, res) -> seenUserId.set(MDC.get(RequestCorrelationFilter.MDC_USER_ID)));

        assertThat(seenUserId.get()).isNull();
    }
}
