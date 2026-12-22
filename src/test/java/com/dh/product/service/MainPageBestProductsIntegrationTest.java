package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.CacheNames;
import com.dh.product.controller.MainPageController;
import com.dh.product.dto.ProductDtos.ProductSummaryResponse;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * 베스트 상품의 순위·폴백(gateway#414). order.api 자리에 실제 HTTP 서버를 띄운다 — 타임아웃·서킷브레이커·
 * "기다리는 동안 DB 커넥션을 쥐지 않는다"는 클라이언트를 목으로 바꾸면 확인할 수 없다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class MainPageBestProductsIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile int status;
    private static volatile String body;
    private static volatile Runnable whileWaiting;
    private static volatile Runnable beforeBody;
    private static volatile String lastQuery;
    private static final HttpServer orderApi = startOrderApi();

    private static HttpServer startOrderApi() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.createContext("/internal/product-sales/top", exchange -> {
                calls.incrementAndGet();
                lastQuery = exchange.getRequestURI().getQuery();
                whileWaiting.run();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().flush();
                beforeBody.run();
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopOrderApi() {
        orderApi.stop(0);
    }

    @DynamicPropertySource
    static void orderApiUrl(DynamicPropertyRegistry registry) {
        registry.add("order-api.base-url", () -> "http://127.0.0.1:" + orderApi.getAddress().getPort());
    }

    @TestConfiguration
    static class LocalCacheConfig {
        @Bean
        @Primary
        CacheManager testCacheManager() {
            return new ConcurrentMapCacheManager(CacheNames.PRODUCT, CacheNames.MAIN_BEST, CacheNames.MAIN_NEW,
                    CacheNames.MAIN_BY_CATEGORY, CacheNames.MAIN_BANNERS);
        }
    }

    @Autowired
    private MainPageService mainPageService;
    @Autowired
    private CacheManager cacheManager;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;
    @Autowired
    private HikariDataSource dataSource;
    @Autowired
    private JdbcTemplate jdbc;

    private Long categoryId;

    @BeforeEach
    void setUp() {
        cacheManager.getCache(CacheNames.MAIN_BEST).clear();
        circuitBreakers.circuitBreaker("orderApiSales").reset();
        // 시드 카탈로그(V8)가 최신순에 섞이지 않게 감춘다.
        jdbc.update("UPDATE products SET status = 'PAUSED'");
        categoryId = jdbc.queryForObject("SELECT min(id) FROM categories", Long.class);
        calls.set(0);
        status = 200;
        whileWaiting = () -> { };
        beforeBody = () -> { };
        sold();
    }

    private Long product(String status) {
        return jdbc.queryForObject("""
                INSERT INTO products (name, category_id, seller_id, status, created_at, updated_at)
                VALUES ('p', ?, 1, ?, ?, ?) RETURNING id""",
                Long.class, categoryId, status, LocalDateTime.now(), LocalDateTime.now());
    }

    private static void sold(long... productIds) {
        body = LongStream.of(productIds).mapToObj(id -> "{\"productId\":" + id + ",\"soldQuantity\":1}")
                .collect(Collectors.joining(",", "[", "]"));
    }

    private List<Long> best(int limit) {
        return mainPageService.getBestProducts(limit).stream().map(ProductSummaryResponse::id).toList();
    }

    @Test
    @DisplayName("판매량 순서대로 보여 주고 캐시한다 - 최신순과 다르다")
    void ranksBySales() {
        Long first = product("LIVE");
        Long second = product("LIVE");
        Long third = product("LIVE");
        sold(second, first, third);

        assertThat(best(3)).containsExactly(second, first, third);
        assertThat(best(3)).containsExactly(second, first, third);
        assertThat(calls).as("두 번째는 캐시에서 나온다").hasValue(1);
        assertThat(lastQuery).isEqualTo("days=30&limit=100");
    }

    @Test
    @DisplayName("판매 데이터가 모자라면 나머지를 최신순으로 채우고, 같은 상품을 두 번 넣지 않는다")
    void fillsShortageWithNewest() {
        Long oldest = product("LIVE");
        Long middle = product("LIVE");
        Long newest = product("LIVE");
        sold(middle);

        assertThat(best(3)).containsExactly(middle, newest, oldest);
        assertThat(best(2)).containsExactly(middle, newest);
        assertThat(best(10)).as("상품 자체가 모자라면 있는 만큼만").containsExactly(middle, newest, oldest);
    }

    @Test
    @DisplayName("많이 팔렸어도 숨김·삭제된 상품은 빠지고 다음 순위가 올라온다")
    void skipsProductsNotLive() {
        Long hidden = product("PAUSED");
        Long live = product("LIVE");
        Long runnerUp = product("LIVE");
        sold(hidden, 999_999_999L, live, runnerUp);

        assertThat(best(1)).containsExactly(live);
        assertThat(best(2)).containsExactly(live, runnerUp);
    }

    @Test
    @DisplayName("order.api 가 오류·깨진 응답을 주면 최신순으로 대신한다")
    void fallsBackOnError() {
        Long older = product("LIVE");
        Long newer = product("LIVE");
        sold(older);
        status = 503;
        assertThat(best(2)).containsExactly(newer, older);

        cacheManager.getCache(CacheNames.MAIN_BEST).clear();
        status = 200;
        body = "not json";
        assertThat(best(2)).containsExactly(newer, older);
    }

    @Test
    @DisplayName("order.api 가 답하지 않아도 타임아웃 뒤 최신순으로 답한다")
    void fallsBackOnTimeout() {
        Long id = product("LIVE");
        whileWaiting = () -> sleep(4_000);

        long started = System.nanoTime();
        assertThat(best(1)).containsExactly(id);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(3_500));
    }

    @Test
    @DisplayName("헤더만 오고 본문이 늦어져도 타임아웃 뒤 최신순으로 답한다")
    void fallsBackWhenBodyStalls() {
        Long id = product("LIVE");
        beforeBody = () -> sleep(4_000);

        long started = System.nanoTime();
        assertThat(best(1)).containsExactly(id);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(3_500));
    }

    @Test
    @DisplayName("limit 이 1 보다 작으면 1 로 본다 - 오류는 캐시되지 않아 요청마다 order.api 를 부르게 된다")
    void clampsLimit() {
        Long id = product("LIVE");
        MainPageController controller = new MainPageController(mainPageService);

        assertThat(controller.getBestProducts(-1)).extracting(ProductSummaryResponse::id).containsExactly(id);
        assertThat(controller.getBestProducts(0)).hasSize(1);
        assertThat(calls).hasValue(1);
    }

    @Test
    @DisplayName("실패가 이어지면 회로가 열려 order.api 를 더 부르지 않는다")
    void opensCircuit() {
        Long id = product("LIVE");
        status = 500;
        for (int i = 0; i < 5; i++) {
            cacheManager.getCache(CacheNames.MAIN_BEST).clear();
            best(1);
        }
        assertThat(circuitBreakers.circuitBreaker("orderApiSales").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        cacheManager.getCache(CacheNames.MAIN_BEST).clear();
        assertThat(best(1)).containsExactly(id);
        assertThat(calls).hasValue(5);
    }

    @Test
    @DisplayName("order.api 를 기다리는 동안 DB 커넥션을 쥐지 않고, 동시 요청은 한 번만 부른다")
    void holdsNoConnectionWhileWaiting() throws Exception {
        product("LIVE");
        AtomicInteger activeDuringCall = new AtomicInteger(-1);
        whileWaiting = () -> {
            sleep(700); // 두 번째 요청이 도착해 SingleFlight 에서 기다릴 시간.
            activeDuringCall.set(dataSource.getHikariPoolMXBean().getActiveConnections());
        };

        CompletableFuture<?> a = CompletableFuture.supplyAsync(() -> best(1));
        CompletableFuture<?> b = CompletableFuture.supplyAsync(() -> best(1));
        CompletableFuture.allOf(a, b).get(20, TimeUnit.SECONDS);

        assertThat(activeDuringCall).hasValue(0);
        assertThat(calls).hasValue(1);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
