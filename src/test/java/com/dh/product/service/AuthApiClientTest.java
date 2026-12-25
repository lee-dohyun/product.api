package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import com.dh.product.config.RequestCorrelationFilter;
import com.dh.product.service.AuthApiClient.NotificationResult;
import com.sun.net.httpserver.HttpServer;

/** {@link AuthApiClient} HTTP 응답 코드 매핑 및 요청 헤더 전파 단위 테스트 (gateway#461, gateway#462). */
class AuthApiClientTest {

    private HttpServer server;
    private AuthApiClient client;
    private final AtomicInteger statusCode = new AtomicInteger(201);
    private final AtomicReference<String> capturedBody = new AtomicReference<>();
    private final AtomicReference<String> capturedRequestId = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/notifications", exchange -> {
            capturedRequestId.set(exchange.getRequestHeaders().getFirst(RequestCorrelationFilter.REQUEST_ID_HEADER));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statusCode.get(), resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        client = new AuthApiClient("http://127.0.0.1:" + port);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("201/200/404/400/비-https linkUrl 응답을 enum 으로 매핑하고 X-Request-Id 를 전파한다")
    void mapsStatusesAndPropagatesRequestId() {
        MDC.put(RequestCorrelationFilter.MDC_REQUEST_ID, "req-123");

        statusCode.set(201);
        assertThat(client.createNotification(
                "user-1", "RESTOCK_ALERT", "재입고", "내용",
                "https://product.posselect.com/products/1", "dedup-1"))
                .isEqualTo(NotificationResult.CREATED);
        assertThat(capturedRequestId.get()).isEqualTo("req-123");
        assertThat(capturedBody.get()).contains("\"dedupKey\":\"dedup-1\"");

        statusCode.set(200);
        assertThat(client.createNotification(
                "user-1", "RESTOCK_ALERT", "재입고", "내용",
                "https://product.posselect.com/products/1", "dedup-1"))
                .isEqualTo(NotificationResult.DUPLICATE);

        statusCode.set(404);
        assertThat(client.createNotification(
                "user-missing", "RESTOCK_ALERT", "재입고", "내용",
                "https://product.posselect.com/products/1", "dedup-2"))
                .isEqualTo(NotificationResult.MEMBER_NOT_FOUND);

        statusCode.set(400);
        assertThat(client.createNotification(
                "user-1", "RESTOCK_ALERT", "재입고", "내용",
                "https://product.posselect.com/products/1", "dedup-3"))
                .isEqualTo(NotificationResult.FAILED);

        capturedBody.set(null);
        assertThat(client.createNotification(
                "user-1", "RESTOCK_ALERT", "재입고", "내용",
                "http://insecure.example.com/p/1", "dedup-4"))
                .isEqualTo(NotificationResult.FAILED);
        assertThat(capturedBody.get()).isNull();
    }
}
