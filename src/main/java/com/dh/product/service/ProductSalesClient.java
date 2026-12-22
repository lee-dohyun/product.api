package com.dh.product.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.dh.product.config.RequestCorrelationFilter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

/**
 * order.api 의 상품별 판매 수량 상위 조회(gateway#414). 반드시 DB 트랜잭션 바깥에서 부른다(캐논 §3).
 *
 * <p>메인 페이지가 기다리는 호출이라 타임아웃을 짧게 둔다. 실패는 던진다 — 무엇으로 대신할지는
 * {@link MainPageService} 가 정한다.
 *
 * @author leedohyun
 * @since 2026-12-22
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/414">gateway#414</a>
 */
@Component
public class ProductSalesClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private final String baseUrl;
    private final int days;
    private final ObjectMapper objectMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    public ProductSalesClient(
            @Value("${order-api.base-url}") String baseUrl,
            @Value("${main-page.best-sales-days}") int days) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.days = days;
    }

    private record ProductSales(Long productId, long soldQuantity) {
    }

    /** @return 많이 팔린 순서의 상품 id. 지금 판매 중이 아닌 상품도 섞여 있다 */
    @CircuitBreaker(name = "orderApiSales")
    public List<Long> topSellingProductIds(int limit) {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/internal/product-sales/top?days=" + days + "&limit=" + limit))
                .header("Accept", "application/json")
                .GET();
        String requestId = MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID);
        if (requestId != null && !requestId.isBlank()) {
            request.header(RequestCorrelationFilter.REQUEST_ID_HEADER, requestId);
        }
        try {
            HttpResponse<String> response = send(request.build());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("order.api 판매량 조회 실패 (status=" + response.statusCode() + ")");
            }
            return objectMapper.readValue(response.body(), new TypeReference<List<ProductSales>>() {
            }).stream().map(ProductSales::productId).toList();
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw new IllegalStateException("order.api 판매량 조회 실패", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("order.api 판매량 조회 중단", e);
        }
    }

    /**
     * {@link HttpRequest#timeout()} 은 응답 헤더가 오면 멈춘다. 본문이 늦어질 때도 끊기도록 전체 시간을 잰다.
     */
    private HttpResponse<String> send(HttpRequest request)
            throws InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<HttpResponse<String>> response =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return response.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            response.cancel(true); // 이미 끝났으면 아무 일도 하지 않는다.
        }
    }
}
