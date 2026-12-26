package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** 회원 탈퇴 파기(gateway#446)를 실제 PostgreSQL·Redis 에 남은 행과 키로 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MemberDataPurgeIntegrationTest {

    private static final String LEAVER = "sub-leaver";
    private static final String OTHER = "sub-other";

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

    private Long productId;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM product_reviews");
        jdbc.update("DELETE FROM wishlist_items");
        productId = jdbc.queryForObject("SELECT id FROM products ORDER BY id LIMIT 1", Long.class);
        for (String sub : new String[] {LEAVER, OTHER}) {
            long orderItemId = sub.equals(LEAVER) ? 1 : 2;
            jdbc.update("""
                    INSERT INTO product_reviews (product_id, order_id, order_item_id, user_id, author_display_name,
                                                 rating, content)
                    VALUES (?, ?, ?, ?, '홍길동', 4, '잘 쓰고 있어요')
                    """, productId, orderItemId, orderItemId, sub);
            jdbc.update("INSERT INTO wishlist_items (user_id, product_id) VALUES (?, ?)", sub, productId);
            redis.opsForValue().set("cart:user:" + sub, "{\"1\":2}");
        }
    }

    @Test
    @DisplayName("리뷰는 이름·회원 연결만 지워지고 찜·장바구니는 삭제되며, 두 번 불러도 같고 다른 회원은 그대로다")
    void purgesOnlyTheLeaver() throws Exception {
        purge(LEAVER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.anonymizedReviews").value(1))
                .andExpect(jsonPath("$.deletedWishlistItems").value(1));
        purge(LEAVER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.anonymizedReviews").value(0))
                .andExpect(jsonPath("$.deletedWishlistItems").value(0));

        assertThat(count("product_reviews WHERE user_id = ?", LEAVER)).isZero();
        assertThat(count("wishlist_items WHERE user_id = ?", LEAVER)).isZero();
        assertThat(redis.hasKey("cart:user:" + LEAVER)).isFalse();

        Map<String, Object> review = jdbc.queryForMap("SELECT * FROM product_reviews WHERE order_item_id = 1");
        assertThat(review.get("user_id")).isNull();
        assertThat(review.get("author_display_name")).isNull();
        assertThat(review.get("content")).isEqualTo("잘 쓰고 있어요");
        assertThat(((Number) review.get("rating")).intValue()).isEqualTo(4);

        assertThat(count("product_reviews WHERE user_id = ? AND author_display_name = '홍길동'", OTHER)).isOne();
        assertThat(count("wishlist_items WHERE user_id = ?", OTHER)).isOne();
        assertThat(redis.hasKey("cart:user:" + OTHER)).isTrue();
    }

    @Test
    @DisplayName("익명이 된 리뷰는 목록에 그대로 나오고, 다른 회원은 도움이 돼요만 누를 수 있고 수정·삭제는 404 다")
    void anonymizedReviewStaysReadableAndOwnerless() throws Exception {
        purge(LEAVER).andExpect(status().isOk());
        Long reviewId = jdbc.queryForObject("SELECT id FROM product_reviews WHERE order_item_id = 1", Long.class);

        mockMvc.perform(get("/api/products/{id}/reviews", productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2));
        mockMvc.perform(post("/api/reviews/{id}/helpful", reviewId).header("X-User-Id", OTHER))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/reviews/{id}", reviewId).header("X-User-Id", OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\": 1, \"content\": \"다른 회원의 리뷰를 고치려는 시도\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/reviews/{id}", reviewId).header("X-User-Id", OTHER))
                .andExpect(status().isNotFound());
        assertThat(count("product_reviews WHERE id = ?", reviewId)).isOne();
    }

    @Test
    @DisplayName("회원 식별자가 비어 있으면 400 이고 아무것도 지우지 않는다")
    void blankUserIdIsRejected() throws Exception {
        purge(" ").andExpect(status().isBadRequest());
        assertThat(count("wishlist_items WHERE user_id <> ?", "")).isEqualTo(2);
    }

    private org.springframework.test.web.servlet.ResultActions purge(String userId) throws Exception {
        return mockMvc.perform(post("/internal/member-data/purge")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + userId + "\"}"));
    }

    private int count(String fromWhere, Object arg) {
        return jdbc.queryForObject("SELECT count(*) FROM " + fromWhere, Integer.class, arg);
    }
}
