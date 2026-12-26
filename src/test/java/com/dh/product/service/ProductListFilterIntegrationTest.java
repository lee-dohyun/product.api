package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.CacheNames;
import com.dh.product.dto.ProductDtos.ProductCreateRequest;
import com.dh.product.dto.ProductDtos.ProductSummaryResponse;

/**
 * 공개 목록의 정렬·가격·품절 조건과 브랜드 검색(gateway#413). 가격은 오퍼·SKU 를 조인한 서브쿼리로 구하므로
 * 실제 DB 에서, 화면에 나가는 대표가와 같은 값으로 걸러지고 정렬되는지 확인한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ProductListFilterIntegrationTest {

    private static final Long CATEGORY_ID = 9108L;

    /** 이 테스트가 만든 상품만 고르는 검색어(상품명에 들어 있다). */
    private static final String TAG = "거름망";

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
                    CacheNames.PRODUCT, CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY);
        }
    }

    @Autowired
    private ProductService productService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MockMvc mockMvc;

    /** 대표가 3000 / 재고 있음 / 평점 4.0. SKU 가격은 5000 이지만 판매 중 오퍼가 3000 이다. */
    private Long offerPriced;
    /** 대표가 2000 / 품절 / 평점 없음. 더 싼 비활성 SKU(100원, 재고 9)는 가격에도 재고에도 치지 않는다. */
    private Long soldOut;
    /** 대표가 7000 / 재고 있음 / 평점 4.9. 더 싼 오퍼(10원)는 PAUSED 라 치지 않는다. */
    private Long expensive;
    /** 활성 SKU 가 없어 팔 수 있는 가격이 없다. */
    private Long noActiveSku;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM inventory_transactions WHERE inventory_id IN (SELECT i.id FROM inventories i "
                + "JOIN product_variants v ON v.id = i.variant_id JOIN products p ON p.id = v.product_id "
                + "WHERE p.name LIKE ?)", TAG + "%");
        jdbc.update("DELETE FROM products WHERE name LIKE ?", TAG + "%");

        offerPriced = create("오퍼가", "5000", 3, "4.0", "코어랩스");
        jdbc.update("UPDATE offers SET price = 3000 WHERE product_variant_id = ?", variantOf(offerPriced));

        soldOut = create("품절", "2000", 0, null, null);
        Long inactive = jdbc.queryForObject("INSERT INTO product_variants (product_id, sku, price, active, created_at, "
                + "updated_at) VALUES (?, NULL, 100, false, now(), now()) RETURNING id", Long.class, soldOut);
        jdbc.update("INSERT INTO inventories (variant_id, quantity, version, created_at, updated_at) "
                + "VALUES (?, 9, 0, now(), now())", inactive);

        expensive = create("비싼", "7000", 1, "4.9", "무드하우스");
        Long otherSeller = jdbc.queryForObject("INSERT INTO sellers (name, "
                + "business_registration_no, representative_name, address, phone, email, status, type) "
                + "VALUES ('다른 판매자', '-', '-', '-', '-', '-', 'ACTIVE', 'SUPPLIER') RETURNING id", Long.class);
        jdbc.update("INSERT INTO offers (seller_id, product_variant_id, price, status) VALUES (?, ?, 10, 'PAUSED')",
                otherSeller, variantOf(expensive));

        noActiveSku = create("SKU 없음", "4000", 5, "5.0", null);
        jdbc.update("UPDATE product_variants SET active = false WHERE product_id = ?", noActiveSku);
    }

    private Long create(String name, String price, int stock, String rating, String brand) {
        return create(name, price, stock, rating, 0, null, false, brand, "LIVE");
    }

    private Long create(String name, String price, int stock, String rating, int reviewCount,
            String listPrice, boolean freeShipping, String brand, String status) {
        Long id = productService.createProduct(new ProductCreateRequest(
                CATEGORY_ID, TAG + " " + name, null, new BigDecimal(price), stock, List.of(),
                listPrice != null ? new BigDecimal(listPrice) : null, null, null, null, freeShipping, brand, null,
                status)).id();
        // createProduct 는 서버 소유 집계값(ratingAvg/reviewCount)을 무시하므로 테스트 데이터는 DB 에 직접 심는다.
        if (rating != null || reviewCount > 0) {
            jdbc.update("UPDATE products SET rating_avg = ?, review_count = ? WHERE id = ?",
                    rating != null ? new BigDecimal(rating) : null, reviewCount, id);
        }
        return id;
    }

    private Long variantOf(Long productId) {
        return jdbc.queryForObject("SELECT id FROM product_variants WHERE product_id = ? AND active", Long.class,
                productId);
    }

    private List<ProductSummaryResponse> list(Long min, Long max, boolean inStock, ProductSort sort) {
        return productService.listProductsPage(
                new ProductListCondition(null, TAG, min, max, inStock, sort), false, 0, 20).getContent();
    }

    private List<Long> ids(Long min, Long max, boolean inStock, ProductSort sort) {
        return list(min, max, inStock, sort).stream().map(ProductSummaryResponse::id).toList();
    }

    @Test
    void sortsByDisplayedPriceRatingAndNewest() {
        assertThat(ids(null, null, false, ProductSort.LATEST))
                .containsExactly(noActiveSku, expensive, soldOut, offerPriced);
        assertThat(ids(null, null, false, ProductSort.PRICE_ASC))
                .as("팔 수 있는 가격이 없는 상품은 맨 뒤").containsExactly(soldOut, offerPriced, expensive, noActiveSku);
        assertThat(ids(null, null, false, ProductSort.PRICE_DESC))
                .containsExactly(expensive, offerPriced, soldOut, noActiveSku);
        assertThat(ids(null, null, false, ProductSort.RATING_DESC))
                .as("평점 없는 상품은 맨 뒤").containsExactly(noActiveSku, expensive, offerPriced, soldOut);

        assertThat(list(null, null, false, ProductSort.PRICE_ASC).subList(0, 3))
                .as("정렬에 쓴 값이 화면에 나가는 대표가와 같다").extracting(p -> p.price().intValue())
                .containsExactly(2000, 3000, 7000);
    }

    @Test
    void filtersByDisplayedPriceInclusive() {
        assertThat(ids(3000L, null, false, ProductSort.PRICE_ASC)).containsExactly(offerPriced, expensive);
        assertThat(ids(null, 3000L, false, ProductSort.PRICE_ASC)).containsExactly(soldOut, offerPriced);
        assertThat(ids(2001L, 6999L, false, ProductSort.PRICE_ASC)).containsExactly(offerPriced);
        assertThat(ids(0L, 1000L, false, ProductSort.PRICE_ASC))
                .as("비활성 SKU(100원)·중지 오퍼(10원)·활성 SKU 없는 상품은 가격에 안 걸린다").isEmpty();
    }

    @Test
    void inStockExcludesExactlyTheProductsShownAsSoldOut() {
        assertThat(ids(null, null, true, ProductSort.PRICE_ASC)).containsExactly(offerPriced, expensive);
        assertThat(list(null, null, false, ProductSort.LATEST)).filteredOn(p -> p.stockQuantity() == 0)
                .extracting(ProductSummaryResponse::id).containsExactlyInAnyOrder(soldOut, noActiveSku);
    }

    /** 조건을 건 채로 쪽을 넘겨도 겹치거나 빠지지 않고, total 은 조건에 맞는 개수다. */
    @Test
    void pagingKeepsFilterAndSort() {
        var condition = new ProductListCondition(null, TAG, 1L, null, false, ProductSort.PRICE_DESC);
        var first = productService.listProductsPage(condition, false, 0, 2);
        var second = productService.listProductsPage(condition, false, 1, 2);

        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(ProductSummaryResponse::id).containsExactly(expensive, offerPriced);
        assertThat(second.getContent()).extracting(ProductSummaryResponse::id).containsExactly(soldOut);
    }

    @Test
    void searchMatchesBrandToo() throws Exception {
        mockMvc.perform(get("/api/products").param("q", "코어랩스").param("minPrice", "3000").param("maxPrice", "3000")
                        .param("inStock", "true").param("sort", "price_asc"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(offerPriced));
    }

    /** gateway#447 - excludeDemo=true 는 데모 상품을 빼고 X-Total-Count 도 그 기준으로 센다. 새 상품 기본값은 false. */
    @Test
    void excludeDemoFiltersOutDemoProductsAndExposesIsDemoOnDetail() throws Exception {
        jdbc.update("UPDATE products SET is_demo = TRUE WHERE id = ?", soldOut);
        // 테스트에서 이미 만든 상품들의 기본 is_demo 는 false 여야 한다.
        Boolean createdIsDemo = jdbc.queryForObject("SELECT is_demo FROM products WHERE id = ?", Boolean.class, offerPriced);
        assertThat(createdIsDemo).isFalse();

        // 기본값(excludeDemo=false): 4건 모두 포함
        mockMvc.perform(get("/api/products").param("q", TAG))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "4"));

        // excludeDemo=true: 데모 상품(soldOut) 제외 → 3건
        mockMvc.perform(get("/api/products").param("q", TAG).param("excludeDemo", "true"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "3"))
                .andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem(soldOut.intValue()))));

        // 상세 응답: 데모는 isDemo=true, 새 상품은 isDemo=false
        mockMvc.perform(get("/api/products/{id}", soldOut))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isDemo").value(true));
        mockMvc.perform(get("/api/products/{id}", offerPriced))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isDemo").value(false));
    }

    @ParameterizedTest
    @ValueSource(strings = { "sort=cheapest", "sort=PRICE_ASC", "minPrice=-1", "maxPrice=-1", "minPrice=abc",
            "minPrice=2000&maxPrice=1000", "inStock=maybe", "size=101", "minRating=-0.1", "minRating=5.1" })
    void invalidParametersAreRejected(String query) throws Exception {
        mockMvc.perform(get("/api/products?" + query)).andExpect(status().isBadRequest());
    }

    @Test
    void multiKeywordAndSearchMatchesEveryTokenAcrossNameAndBrand() throws Exception {
        mockMvc.perform(get("/api/products").param("q", TAG + " 코어랩스"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(offerPriced));

        mockMvc.perform(get("/api/products").param("q", TAG + " 없는단어"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "0"));
    }

    @Test
    void sortsByReviewCountAndDiscountRatioAndFiltersByFreeShippingMinRatingBrand() throws Exception {
        Long lowDiscount = create("소폭할인", "8000", 2, "4.5", 5, "10000", true, "코어랩스", "LIVE"); // 20%
        Long highDiscount = create("대폭할인", "5000", 2, "4.5", 20, "10000", false, "무드하우스", "LIVE"); // 50%
        Long noDiscount = create("정가판매", "9000", 2, "3.0", 2, "9000", true, "코어랩스", "LIVE"); // 0%

        // discount_desc: 50% -> 20% -> discount null/0 last
        mockMvc.perform(get("/api/products").param("q", TAG).param("sort", "discount_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(highDiscount))
                .andExpect(jsonPath("$[1].id").value(lowDiscount));

        // review_count_desc: 20 -> 5 -> 2
        mockMvc.perform(get("/api/products").param("q", TAG).param("sort", "review_count_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(highDiscount))
                .andExpect(jsonPath("$[1].id").value(lowDiscount))
                .andExpect(jsonPath("$[2].id").value(noDiscount));

        // rating_desc primary rating (4.9 expensive first), secondary reviewCount DESC (4.5/20 before 4.5/5)
        mockMvc.perform(get("/api/products").param("q", TAG).param("minRating", "4.5").param("maxPrice", "8000")
                        .param("sort", "rating_desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(expensive))
                .andExpect(jsonPath("$[1].id").value(highDiscount))
                .andExpect(jsonPath("$[2].id").value(lowDiscount));

        // freeShipping=true & brand filter
        mockMvc.perform(get("/api/products").param("q", TAG).param("freeShipping", "true").param("brand", "코어랩스"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(jsonPath("$[0].id").value(noDiscount))
                .andExpect(jsonPath("$[1].id").value(lowDiscount));
    }

    @Test
    void relatedAndBatchSummariesEndpointsWorkAndHideNonLive() throws Exception {
        Long draft = create("비공개", "1000", 1, null, 0, null, false, null, "DRAFT");

        // /summaries route does NOT collide with /{id}, preserves order, dedupes, excludes DRAFT
        mockMvc.perform(get("/api/products/summaries")
                        .param("ids", draft + "," + expensive + "," + offerPriced + "," + expensive))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(expensive))
                .andExpect(jsonPath("$[1].id").value(offerPriced));

        // /related returns same-category LIVE excluding self, 404 on DRAFT
        mockMvc.perform(get("/api/products/{id}/related", draft))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/products/{id}/related", offerPriced).param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").isNumber());
    }

    /** 한글 검색어가 V31 인덱스로 좁혀지는가. 상품이 적으면 순차 스캔이 더 싸므로 그 선택지만 끄고 본다. */
    @ParameterizedTest
    @ValueSource(strings = { "name", "brand" })
    void koreanKeywordUsesTrigramIndex(String column) {
        String plan = jdbc.execute((java.sql.Connection connection) -> {
            try (var statement = connection.createStatement()) {
                statement.execute("SET enable_seqscan = off");
                try (var rs = statement.executeQuery(
                        "EXPLAIN SELECT id FROM products WHERE lower(" + column + ") LIKE '%키보드%' ESCAPE '\\'")) {
                    StringBuilder lines = new StringBuilder();
                    while (rs.next()) {
                        lines.append(rs.getString(1)).append('\n');
                    }
                    return lines.toString();
                } finally {
                    statement.execute("RESET enable_seqscan");
                }
            }
        });
        assertThat(plan).contains("idx_products_" + column + "_trgm");
    }
}
