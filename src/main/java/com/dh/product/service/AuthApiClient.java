package com.dh.product.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.dh.product.config.RequestCorrelationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

/**
 * auth.api 내부 알림 발송 클라이언트 (gateway#461, gateway#462).
 *
 * <p><b>반드시 DB 트랜잭션 바깥에서 호출해야 한다</b>({@code ~/msa/AGENTS.md} §3 트랜잭션 규칙).
 * 호출 실패 시 예외를 던지지 않고 {@link NotificationResult#FAILED} 로 돌려주어
 * Q&amp;A 답변이나 재고 조정/복원 흐름을 깨뜨리지 않는다.
 */
@Component
public class AuthApiClient {

    private static final Logger log = LoggerFactory.getLogger(AuthApiClient.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);

    private final String baseUrl;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();

    public AuthApiClient(
            @Value("${auth-api.base-url:http://auth-api.customer.svc.cluster.local:8080}") String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public enum NotificationResult {
        CREATED,
        DUPLICATE,
        MEMBER_NOT_FOUND,
        FAILED
    }

    private record CreateNotificationPayload(
            String userId,
            String type,
            String title,
            String body,
            String linkUrl,
            String dedupKey) {
    }

    @CircuitBreaker(name = "authApiNotification", fallbackMethod = "notificationFallback")
    public NotificationResult createNotification(
            String userId,
            String type,
            String title,
            String body,
            String linkUrl,
            String dedupKey) {
        if (linkUrl == null || !linkUrl.startsWith("https://")) {
            log.warn("auth.api 알림 linkUrl 은 https:// 절대 URL 이어야 함: type={} dedupKey={}", type, dedupKey);
            return NotificationResult.FAILED;
        }
        try {
            String json = objectMapper.writeValueAsString(
                    new CreateNotificationPayload(userId, type, title, body, linkUrl, dedupKey));
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/notifications"))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            String requestId = MDC.get(RequestCorrelationFilter.MDC_REQUEST_ID);
            if (requestId != null && !requestId.isBlank()) {
                builder.header(RequestCorrelationFilter.REQUEST_ID_HEADER, requestId);
            }
            HttpResponse<String> response = send(builder.build());
            int status = response.statusCode();
            if (status == 201) {
                return NotificationResult.CREATED;
            }
            if (status == 200) {
                return NotificationResult.DUPLICATE;
            }
            if (status == 404) {
                return NotificationResult.MEMBER_NOT_FOUND;
            }
            if (status >= 500) {
                // 5xx 는 서킷브레이커 실패로 집계되도록 예외를 던지고 fallback 에서 FAILED 로 변환한다.
                throw new IllegalStateException("auth.api 알림 응답 오류: status=" + status);
            }
            log.warn("auth.api 알림 거절: status={} type={} dedupKey={}", status, type, dedupKey);
            return NotificationResult.FAILED;
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw new IllegalStateException("auth.api 알림 호출 실패: type=" + type + ", dedupKey=" + dedupKey, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("auth.api 알림 호출 중단: type=" + type + ", dedupKey=" + dedupKey, e);
        }
    }

    @SuppressWarnings("unused")
    private NotificationResult notificationFallback(
            String userId,
            String type,
            String title,
            String body,
            String linkUrl,
            String dedupKey,
            Throwable cause) {
        log.warn("auth.api 알림 발송 실패(fallback): type={} dedupKey={} reason={}",
                type, dedupKey, cause.getMessage());
        return NotificationResult.FAILED;
    }

    /**
     * {@link HttpRequest#timeout()} 은 응답 헤더가 오면 멈춘다. 본문이 늦어질 때도 끊기도록 전체 시간을 제한한다.
     */
    private HttpResponse<String> send(HttpRequest request)
            throws InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<HttpResponse<String>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return future.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            future.cancel(true);
        }
    }
}
