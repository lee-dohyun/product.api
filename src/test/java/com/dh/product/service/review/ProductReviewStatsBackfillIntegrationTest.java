package com.dh.product.service.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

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
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.CacheNames;
import com.dh.product.repository.ProductReviewRepository;
import com.dh.product.repository.ProductReviewRepository.ReviewStatsRow;

/**
 * {@code V39__recalculate_product_review_stats.sql} 백필 마이그레이션이
 * {@link ReviewStore#recalculateProductStats} 와 동일한 규칙으로
 * {@code products.rating_avg}, {@code products.review_count} 를 재집계하는지 검증한다.
 *
 * @author antigravity
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/product.api/issues/176">product.api#176</a>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class ProductReviewStatsBackfillIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @TestConfiguration
    static class LocalCacheConfig {
        @Bean
        @Primary
        CacheManager testCacheManager() {
            return new ConcurrentMapCacheManager(
                    CacheNames.PRODUCT,
                    CacheNames.MAIN_BEST,
                    CacheNames.MAIN_NEW,
                    CacheNames.MAIN_BY_CATEGORY);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ProductReviewRepository reviewRepository;

    private String loadMigrationSql() throws IOException {
        return new ClassPathResource("db/migration/V39__recalculate_product_review_stats.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private Long insertProductWithFakeStats(BigDecimal ratingAvg, int reviewCount) {
        Long categoryId = jdbc.queryForObject("SELECT min(id) FROM categories", Long.class);
        return jdbc.queryForObject("""
                INSERT INTO products (category_id, seller_id, name, status, free_shipping,
                                      rating_avg, review_count, created_at, updated_at)
                VALUES (?, 1, 'stats-backfill-test', 'LIVE', FALSE, ?, ?, NOW(), NOW())
                RETURNING id
                """, Long.class, categoryId, ratingAvg, reviewCount);
    }

    private void insertReview(Long productId, long orderItemId, int rating, String status) {
        jdbc.update("""
                INSERT INTO product_reviews (product_id, order_id, order_item_id, user_id,
                                             author_display_name, rating, content, status)
                VALUES (?, ?, ?, 'user-1', '테스터', ?, '리뷰 내용', ?)
                """, productId, orderItemId, orderItemId, rating, status);
    }

    @Test
    @DisplayName("Flyway V39 적용 후 모든 상품의 rating_avg/review_count 가 VISIBLE 리뷰 집계와 일치한다")
    void allProductsMatchVisibleReviewAggregationAfterFlyway() {
        Integer diffRows = jdbc.queryForObject("""
                WITH agg AS (
                    SELECT product_id,
                           COUNT(*)::int AS review_count,
                           ROUND(AVG(rating)::numeric, 1)::numeric(2,1) AS rating_avg
                      FROM product_reviews
                     WHERE status = 'VISIBLE'
                     GROUP BY product_id
                )
                SELECT count(*)
                  FROM products p
                  LEFT JOIN agg a ON a.product_id = p.id
                 WHERE p.review_count IS DISTINCT FROM COALESCE(a.review_count, 0)
                    OR p.rating_avg IS DISTINCT FROM a.rating_avg
                """, Integer.class);
        assertThat(diffRows).isZero();

        Map<String, Object> demoProduct = jdbc.queryForMap(
                "SELECT rating_avg, review_count FROM products WHERE id = 9128");
        assertThat(demoProduct.get("rating_avg")).isNull();
        assertThat(demoProduct.get("review_count")).isEqualTo(0);
    }

    @Test
    @DisplayName("가짜 통계·숨김 리뷰·반올림 경계값이 모두 ReviewStore 공식과 동일하게 보정되며 멱등하다")
    void migrationRecalculatesHiddenAndVisibleReviewsAndMatchesReviewStoreFormula() throws IOException {
        Long hiddenOnlyId = insertProductWithFakeStats(new BigDecimal("4.3"), 124);
        insertReview(hiddenOnlyId, 990001L, 5, "HIDDEN");

        Long mixedId = insertProductWithFakeStats(new BigDecimal("1.0"), 99);
        insertReview(mixedId, 990002L, 4, "VISIBLE");
        insertReview(mixedId, 990003L, 4, "VISIBLE");
        insertReview(mixedId, 990004L, 5, "VISIBLE");
        insertReview(mixedId, 990005L, 1, "HIDDEN");

        Long halfUpId = insertProductWithFakeStats(new BigDecimal("5.0"), 50);
        insertReview(halfUpId, 990006L, 2, "VISIBLE");
        insertReview(halfUpId, 990007L, 2, "VISIBLE");
        insertReview(halfUpId, 990008L, 2, "VISIBLE");
        insertReview(halfUpId, 990009L, 3, "VISIBLE"); // avg = 2.25 -> HALF_UP = 2.3

        String sql = loadMigrationSql();
        jdbc.execute(sql);

        try {
            Map<String, Object> hiddenOnly = jdbc.queryForMap(
                    "SELECT rating_avg, review_count FROM products WHERE id = ?", hiddenOnlyId);
            assertThat(hiddenOnly.get("rating_avg")).isNull();
            assertThat(hiddenOnly.get("review_count")).isEqualTo(0);

            for (Long id : new Long[] { mixedId, halfUpId }) {
                Map<String, Object> row = jdbc.queryForMap(
                        "SELECT rating_avg, review_count FROM products WHERE id = ?", id);
                ReviewStatsRow stats = reviewRepository.aggregateVisibleStats(id);
                BigDecimal expectedAvg = BigDecimal.valueOf(stats.getRatingAvg())
                        .setScale(1, RoundingMode.HALF_UP);
                assertThat((BigDecimal) row.get("rating_avg")).isEqualByComparingTo(expectedAvg);
                assertThat(row.get("review_count")).isEqualTo((int) stats.getReviewCount());
            }

            assertThat(jdbc.queryForObject("SELECT rating_avg FROM products WHERE id = ?", BigDecimal.class, mixedId))
                    .isEqualByComparingTo("4.3");
            assertThat(jdbc.queryForObject("SELECT rating_avg FROM products WHERE id = ?", BigDecimal.class, halfUpId))
                    .isEqualByComparingTo("2.3");

            // 멱등성 확인: 두 번째 실행 시 변경되는 행이 없어야 한다.
            jdbc.execute(sql);
            assertThat(jdbc.queryForObject("SELECT rating_avg FROM products WHERE id = ?", BigDecimal.class, halfUpId))
                    .isEqualByComparingTo("2.3");
            assertThat(jdbc.queryForObject("SELECT review_count FROM products WHERE id = ?", Integer.class, halfUpId))
                    .isEqualTo(4);
        } finally {
            jdbc.update("DELETE FROM products WHERE id IN (?, ?, ?)", hiddenOnlyId, mixedId, halfUpId);
        }
    }
}
