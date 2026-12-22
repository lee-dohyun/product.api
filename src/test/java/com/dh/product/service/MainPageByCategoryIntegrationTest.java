package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.dto.ProductDtos.ProductSummaryResponse;

import jakarta.persistence.EntityManagerFactory;

/**
 * product.api#160 - 카테고리별 영역은 대분류당 2건만 쓰므로 DB 에서도 그만큼만 읽어야 한다.
 * 선택·정렬·키 순서는 전건을 읽어 메모리에서 고르던 때와 같아야 한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Testcontainers
class MainPageByCategoryIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @TestConfiguration
    static class NoCacheConfig {
        @Bean
        @Primary
        CacheManager testCacheManager() {
            return new NoOpCacheManager();
        }
    }

    @Autowired
    private MainPageService mainPageService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManagerFactory emf;

    private Long category(String name, Long parentId, int sortOrder) {
        return jdbc.queryForObject("""
                INSERT INTO categories (name, parent_id, sort_order, channel_id)
                VALUES (?, ?, ?, 1) RETURNING id""", Long.class, name, parentId, sortOrder);
    }

    private Long product(Long categoryId, String status, LocalDateTime createdAt) {
        return jdbc.queryForObject("""
                INSERT INTO products (name, category_id, seller_id, status, created_at, updated_at)
                VALUES ('p', ?, 1, ?, ?, ?) RETURNING id""", Long.class, categoryId, status, createdAt, createdAt);
    }

    private static List<Long> ids(List<ProductSummaryResponse> products) {
        return products.stream().map(ProductSummaryResponse::id).toList();
    }

    @Test
    void picksNewestTwoLivePerRootAcrossDescendants() {
        LocalDateTime t = LocalDateTime.of(2026, 1, 1, 0, 0);
        Long root = category("t160-root", null, 900);
        Long child = category("t160-child", root, 1);
        Long grandChild = category("t160-grandchild", child, 1);
        Long empty = category("t160-empty", null, 899);
        product(root, "LIVE", t);
        Long second = product(child, "LIVE", t.plusDays(1));
        Long newest = product(grandChild, "LIVE", t.plusDays(2));
        product(child, "DRAFT", t.plusDays(3));

        Map<String, List<ProductSummaryResponse>> result = mainPageService.getProductsByCategory();

        assertThat(ids(result.get(root.toString()))).containsExactly(newest, second);
        assertThat(result.get(empty.toString())).as("상품 없는 대분류도 빈 목록으로 남는다").isEmpty();
        assertThat(result).doesNotContainKeys(child.toString(), grandChild.toString());
    }

    /** 시드 카탈로그(V8) 전체로 변경 전 방식(전건 조회 후 메모리 선택)과 대조한다. */
    @Test
    void matchesFullScanSelectionAndRootOrder() {
        Map<String, List<ProductSummaryResponse>> result = mainPageService.getProductsByCategory();

        List<String> roots = jdbc.queryForList(
                "SELECT id::text FROM categories WHERE parent_id IS NULL ORDER BY sort_order, id", String.class);
        assertThat(new ArrayList<>(result.keySet())).isEqualTo(roots);
        assertThat(result.values()).anySatisfy(products -> assertThat(products).hasSize(2));
        result.forEach((rootId, products) -> assertThat(ids(products)).as("대분류 %s", rootId)
                .isEqualTo(jdbc.queryForList("""
                        SELECT p.id FROM products p
                        LEFT JOIN categories c ON c.id = p.category_id
                        LEFT JOIN categories m ON m.id = c.parent_id
                        WHERE p.status = 'LIVE' AND COALESCE(m.parent_id, c.parent_id, c.id) = ?
                        ORDER BY p.created_at DESC, p.id DESC LIMIT 2""", Long.class, Long.valueOf(rootId))));
    }

    @Test
    void loadsAtMostTwoProductEntitiesPerRoot() {
        Long root = category("t160-many", null, 901);
        for (int i = 0; i < 50; i++) {
            product(root, "LIVE", LocalDateTime.of(2026, 2, 1, 0, 0).plusMinutes(i));
        }
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        Map<String, List<ProductSummaryResponse>> result = mainPageService.getProductsByCategory();

        assertThat(stats.getEntityStatistics("com.dh.product.domain.Product").getLoadCount())
                .isLessThanOrEqualTo(result.size() * 2L);
    }
}
