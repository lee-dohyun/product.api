package com.dh.product.service.review;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.dh.product.config.RequestCorrelationFilter;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * order.api 내부 리뷰 작성 자격 확인 클라이언트 (gateway#333).
 *
 * <p>반드시 DB 트랜잭션 바깥에서 호출해야 한다({@code ~/msa/AGENTS.md} §3 트랜잭션 규칙).
 */
@Component
public class OrderReviewClient {

    private static final Logger log = LoggerFactory.getLogger(OrderReviewClient.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OrderReviewClient(
            @Value("${order-api.base-url:http://order-api.customer.svc.cluster.local:8080}") String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    public record EligibleOrderItem(
            Long orderId,
            Long orderItemId,
            Long productId,
            Long variantId,
            LocalDateTime deliveredAt,
            LocalDateTime createdAt) {
    }

    public record EligibilityCheck(
            boolean eligible,
            Long orderId,
            Long orderItemId,
            Long productId,
            String reason) {
    }

    public List<EligibleOrderItem> listEligibleItems(String userId, Long productId) {
        String encodedUser = URLEncoder.encode(userId, StandardCharsets.UTF_8);
        URI uri = URI.create(baseUrl + "/internal/orders/review-eligibility?userId="
                + encodedUser + "&productId=" + productId);
        HttpRequest request = withCorrelationHeader(HttpRequest.newBuilder(uri)
                .GET()
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json"))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("order.api 리뷰 자격 목록 조회 실패: status={} productId={}", response.statusCode(), productId);
                throw new ReviewOrderApiUnavailableException(
                        "주문 서비스 응답 오류 (HTTP " + response.statusCode() + ")", null);
            }
            return objectMapper.readValue(response.body(), new TypeReference<List<EligibleOrderItem>>() {
            });
        } catch (ReviewOrderApiUnavailableException e) {
            throw e;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("order.api 리뷰 자격 목록 호출 오류: productId={}", productId, e);
            throw new ReviewOrderApiUnavailableException("주문 서비스에 연결할 수 없습니다.", e);
        }
    }

    public EligibilityCheck checkEligibility(Long orderItemId, String userId, Long productId) {
        String encodedUser = URLEncoder.encode(userId, StandardCharsets.UTF_8);
        URI uri = URI.create(baseUrl + "/internal/orders/items/" + orderItemId
                + "/review-eligibility?userId=" + encodedUser + "&productId=" + productId);
        HttpRequest request = withCorrelationHeader(HttpRequest.newBuilder(uri)
                .GET()
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json"))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("order.api 리뷰 단건 자격 검증 실패: status={} orderItemId={}", response.statusCode(), orderItemId);
                throw new ReviewOrderApiUnavailableException(
                        "주문 서비스 응답 오류 (HTTP " + response.statusCode() + ")", null);
            }
            return objectMapper.readValue(response.body(), EligibilityCheck.class);
        } catch (ReviewOrderApiUnavailableException e) {
            throw e;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("order.api 리뷰 단건 자격 검증 호출 오류: orderItemId={}", orderItemId, e);
            throw new ReviewOrderApiUnavailableException("주문 서비스에 연결할 수 없습니다.", e);
        }
    }

    private static HttpRequest.Builder withCorrelationHeader(HttpRequest.Builder builder) {
        String requestId = MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID);
        if (requestId != null && !requestId.isBlank()) {
            builder.header(RequestCorrelationFilter.REQUEST_ID_HEADER, requestId);
        }
        return builder;
    }
}
