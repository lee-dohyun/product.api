package com.dh.product.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.domain.Category;
import com.dh.product.domain.Channel;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductStatus;
import com.dh.product.repository.CategoryRepository;
import com.dh.product.repository.ChannelRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.SellerRepository;

import jakarta.servlet.http.Cookie;

/**
 * 비회원 찜과 로그인 시 병합을 실제 PostgreSQL·Redis 로 검증한다(gateway#479).
 *
 * <p>중복·유실 방지가 유니크 제약, 트랜잭션 커밋 순서, Redis 스크립트에 기대므로 목으로는 증명되지 않는다.
 *
 * @author lee-dohyun
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/479">gateway#479</a>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class GuestWishlistIntegrationTest {

    private static final String USER = "sub-1";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redisContainer = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private ChannelRepository channels;
    @Autowired
    private CategoryRepository categories;
    @Autowired
    private ProductRepository products;
    @Autowired
    private SellerRepository sellers;

    private Category category;
    private Long a;
    private Long b;

    @BeforeEach
    void setUp() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        jdbc.update("DELETE FROM wishlist_items");
        // V4 가 id 를 지정해 넣은 채널을 쓴다 - 시퀀스가 밀려 있지 않아 새로 저장하면 첫 번째가 PK 충돌한다.
        Channel channel = channels.findById(1L).orElseThrow();
        category = new Category();
        category.setName("찜 테스트 " + UUID.randomUUID());
        category.setChannel(channel);
        categories.save(category);
        a = product(ProductStatus.LIVE);
        b = product(ProductStatus.LIVE);
    }

    @AfterEach
    void dropFailureTrigger() {
        jdbc.execute("DROP TRIGGER IF EXISTS fail_wishlist ON wishlist_items");
    }

    @Test
    @DisplayName("비회원이 찜하면 상위 도메인 쿠키를 받고, 목록·ID 조회·해제가 그 쿠키로 이어진다")
    void guestCanAddListAndRemove() throws Exception {
        MockHttpServletResponse first = call(post("/api/wishlists").param("productId", a.toString()));
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getHeader("Set-Cookie"))
                .contains("Domain=posselect.com", "HttpOnly", "Secure", "SameSite=Lax", "Max-Age=2592000");
        Cookie guest = guest(first.getCookie("WISHLIST_ID").getValue());

        Thread.sleep(5); // 찜한 시각(밀리초)이 정렬 기준이다.
        assertThat(call(post("/api/wishlists").param("productId", b.toString()).cookie(guest)).getStatus()).isEqualTo(200);
        // 같은 상품을 또 찜해도 성공이고 순서가 바뀌지 않는다.
        assertThat(call(post("/api/wishlists").param("productId", a.toString()).cookie(guest)).getStatus()).isEqualTo(200);

        assertThat(ids(guest)).isEqualTo("[" + b + "," + a + "]");
        String list = call(get("/api/wishlists").param("size", "1").cookie(guest)).getContentAsString();
        assertThat(list).contains("\"productId\":" + b, "\"last\":false").doesNotContain("\"productId\":" + a + ",");
        assertThat(redis.getExpire("wishlist:guest:" + guest.getValue())).isPositive();

        call(delete("/api/wishlists/" + b).cookie(guest));
        assertThat(ids(guest)).isEqualTo("[" + a + "]");
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("찜하지 않은 비회원은 빈 목록을 받고 쿠키는 받지 않는다")
    void emptyGuestGetsNoCookie() throws Exception {
        MockHttpServletResponse response = call(get("/api/wishlists/product-ids"));
        assertThat(response.getContentAsString()).isEqualTo("[]");
        assertThat(response.getHeader("Set-Cookie")).isNull();
        assertThat(call(get("/api/wishlists")).getContentAsString()).contains("\"content\":[]", "\"last\":true");
    }

    @Test
    @DisplayName("비회원 목록은 미공개·삭제 상품을 빼고, 판매 중지 상품은 구매 불가로 보여 준다")
    void guestListAppliesSameVisibilityAsAccount() throws Exception {
        String id = seed(a, b);
        jdbc.update("UPDATE products SET status = 'DRAFT' WHERE id = ?", a);
        jdbc.update("UPDATE products SET status = 'PAUSED' WHERE id = ?", b);
        redis.opsForZSet().add("wishlist:guest:" + id, "999999999", 1);

        String list = call(get("/api/wishlists").cookie(guest(id))).getContentAsString();

        assertThat(list).contains("\"productId\":" + b, "\"available\":false", "\"totalElements\":1")
                .doesNotContain("\"productId\":" + a + ",");
    }

    @Test
    @DisplayName("비회원 상한을 넘으면 422 와 안내 문구를 주고, 이미 찜한 상품은 계속 성공한다")
    void guestLimit() throws Exception {
        String id = seed(a);
        for (int i = 1; i < 100; i++) {
            redis.opsForZSet().add("wishlist:guest:" + id, String.valueOf(1_000_000 + i), i);
        }
        MockHttpServletResponse over = call(post("/api/wishlists").param("productId", b.toString()).cookie(guest(id)));
        assertThat(over.getStatus()).isEqualTo(422);
        assertThat(over.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("100개까지");
        assertThat(call(post("/api/wishlists").param("productId", a.toString()).cookie(guest(id))).getStatus())
                .isEqualTo(200);
    }

    @Test
    @DisplayName("로그인한 첫 요청에서 계정으로 옮기고 쿠키를 만료시킨다 - 겹치는 상품은 한 번만 남는다")
    void mergesOnFirstMemberRequest() throws Exception {
        call(post("/api/wishlists").param("productId", a.toString()).header("X-User-Id", USER));
        String id = seed(a, b);

        MockHttpServletResponse merged = call(get("/api/wishlists/product-ids")
                .header("X-User-Id", USER).cookie(guest(id)));

        assertThat(merged.getContentAsString()).contains(a.toString(), b.toString());
        assertThat(merged.getHeader("Set-Cookie")).contains("WISHLIST_ID=;", "Max-Age=0", "Domain=posselect.com");
        assertThat(rows()).containsExactlyInAnyOrder(a, b);
        assertThat(redis.hasKey("wishlist:guest:" + id)).isFalse();
        // 로그아웃 후: 쿠키가 없으므로 계정 찜이 보이지 않는다.
        assertThat(call(get("/api/wishlists/product-ids")).getContentAsString()).isEqualTo("[]");
    }

    @Test
    @DisplayName("비회원으로 찜한 상품을 로그인 직후 해제하면 되살아나지 않는다")
    void removeWithGuestCookieWins() throws Exception {
        String id = seed(a, b);
        call(delete("/api/wishlists/" + a).header("X-User-Id", USER).cookie(guest(id)));
        assertThat(rows()).containsExactly(b);
    }

    @Test
    @DisplayName("같은 쿠키로 동시에 병합해도 오류·중복이 없다")
    void concurrentMerge() throws Exception {
        String id = seed(a, b);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<Integer> task = () -> {
                    start.await();
                    return call(get("/api/wishlists").header("X-User-Id", USER).cookie(guest(id))).getStatus();
                };
                results.add(pool.submit(task));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get()).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(rows()).containsExactlyInAnyOrder(a, b);
    }

    @Test
    @DisplayName("병합 중 DB 저장이 실패하면 비회원 찜과 쿠키가 남고, 다음 요청에서 합쳐진다")
    void failedMergeIsRetried() throws Exception {
        String id = seed(a, b);
        jdbc.execute("CREATE OR REPLACE FUNCTION fail_wishlist() RETURNS trigger AS "
                + "$$ BEGIN RAISE EXCEPTION 'boom'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER fail_wishlist BEFORE INSERT ON wishlist_items "
                + "FOR EACH ROW EXECUTE FUNCTION fail_wishlist()");

        MockHttpServletResponse failed = call(get("/api/wishlists/product-ids")
                .header("X-User-Id", USER).cookie(guest(id)));
        assertThat(failed.getStatus()).isEqualTo(200);
        assertThat(failed.getHeader("Set-Cookie")).isNull();
        assertThat(redis.opsForZSet().zCard("wishlist:guest:" + id)).isEqualTo(2);

        dropFailureTrigger();
        call(get("/api/wishlists/product-ids").header("X-User-Id", USER).cookie(guest(id)));
        assertThat(rows()).containsExactlyInAnyOrder(a, b);
    }

    @Test
    @DisplayName("UUID 가 아닌 쿠키로는 다른 키를 읽거나 쓸 수 없다")
    void rejectsForgedCookie() throws Exception {
        redis.opsForZSet().add("wishlist:guest:victim", a.toString(), 1);
        assertThat(ids(guest("victim"))).isEqualTo("[]");
        MockHttpServletResponse added = call(post("/api/wishlists").param("productId", b.toString()).cookie(guest("victim")));
        assertThat(added.getCookie("WISHLIST_ID").getValue()).isNotEqualTo("victim").hasSize(36);
        call(delete("/api/wishlists/" + a).cookie(guest("victim")));
        assertThat(redis.opsForZSet().zCard("wishlist:guest:victim")).isEqualTo(1);
    }

    @Test
    @DisplayName("로그인 유지 중 토큰만 만료된 요청은 비회원으로 처리하지 않고 401 을 준다")
    void expiredLoginIsNotGuest() throws Exception {
        Cookie login = new Cookie("LOGIN_SESSION", "1");
        for (MockHttpServletRequestBuilder request : List.of(
                get("/api/wishlists"),
                get("/api/wishlists/product-ids"),
                post("/api/wishlists").param("productId", a.toString()),
                delete("/api/wishlists/" + a))) {
            assertThat(call(request.cookie(login)).getStatus()).isEqualTo(401);
        }
        assertThat(redis.keys("wishlist:*")).isEmpty();
    }

    private Long product(ProductStatus status) {
        Product product = new Product();
        product.setCategory(category);
        product.setName("찜 상품");
        product.setSeller(sellers.findById(1L).orElseThrow());
        product.setStatus(status);
        return products.save(product).getId();
    }

    private String seed(Long... productIds) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        for (Long productId : productIds) {
            redis.opsForZSet().add("wishlist:guest:" + id, productId.toString(), now++);
        }
        return id;
    }

    private static Cookie guest(String id) {
        return new Cookie("WISHLIST_ID", id);
    }

    private String ids(Cookie guest) throws Exception {
        return call(get("/api/wishlists/product-ids").cookie(guest)).getContentAsString();
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private List<Long> rows() {
        return jdbc.queryForList("SELECT product_id FROM wishlist_items WHERE user_id = ?", Long.class, USER);
    }
}
