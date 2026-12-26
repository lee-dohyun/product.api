package com.dh.product.service.review;

import static org.hamcrest.Matchers.nullValue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.audit.AdminAuditLog;
import com.dh.product.audit.AdminAuditLogRepository;
import com.dh.product.config.AdminJwtVerifier;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;
import com.dh.product.domain.Product;
import com.dh.product.repository.ProductRepository;
import com.dh.product.service.review.OrderReviewClient.EligibilityCheck;
import com.dh.product.service.review.OrderReviewClient.EligibleOrderItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 상품 리뷰 E2E(DB + HTTP + 인터셉터) 통합 테스트 (gateway#333).
 *
 * <p>실제 PostgreSQL(V28 마이그레이션 적용)에서 주문 항목당 1건 중복 방지, 평점·리뷰 수 자동 집계,
 * 타인 삭제 시 404, 멱등 신고, 관리자 숨김/복구 및 감사 로그 기록을 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReviewIntegrationTest {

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
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private AdminAuditLogRepository auditRepository;

    @Autowired
    private CacheManager cacheManager;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @MockitoBean
    private OrderReviewClient orderReviewClient;

    @MockitoBean
    private AdminJwtVerifier adminJwtVerifier;

    private Long productId;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM product_review_reports");
        jdbc.update("DELETE FROM product_reviews");
        jdbc.update("DELETE FROM admin_audit_logs");

        productId = jdbc.queryForObject("SELECT id FROM products ORDER BY id ASC LIMIT 1", Long.class);
        jdbc.update("UPDATE products SET rating_avg = NULL, review_count = 0 WHERE id = ?", productId);
    }

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @MethodSource("gatewayUserNames")
    @DisplayName("게이트웨이가 URL 인코딩한 작성자 이름을 풀어서 저장하고 상세·내 리뷰·관리자에 그대로 보여준다 (product.api#161)")
    void decodesGatewayEncodedAuthorName(String headerValue, String expected) throws Exception {
        given(orderReviewClient.checkEligibility(161L, "user-161", productId))
                .willReturn(new EligibilityCheck(true, 1610L, 161L, productId, null));
        given(adminJwtVerifier.verify(anyString()))
                .willReturn(new AdminPrincipal("admin", "admin", Set.of("SYSTEM_ADMIN")));

        var request = post("/api/products/{id}/reviews", productId)
                .header("X-User-Id", "user-161")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderItemId": 161, "rating": 5, "content": "좋아요"}
                        """);
        if (headerValue != null) {
            request.header("X-User-Name", headerValue);
        }
        mockMvc.perform(request).andExpect(status().isCreated());

        assertThat(jdbc.queryForObject("SELECT author_display_name FROM product_reviews", String.class))
                .isEqualTo(expected);
        mockMvc.perform(get("/api/products/{id}/reviews", productId))
                .andExpect(jsonPath("$.items[0].authorDisplayName").value(expected));
        mockMvc.perform(get("/api/reviews/me").header("X-User-Id", "user-161"))
                .andExpect(jsonPath("$[0].authorDisplayName").value(expected));
        mockMvc.perform(get("/api/admin/reviews").header("Authorization", "Bearer t"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].authorDisplayName").value(expected));
    }

    static Stream<Arguments> gatewayUserNames() {
        return Stream.of(
                Arguments.of(encode("등급테스트"), "등급테스트"),
                Arguments.of(encode("John Smith"), "John Smith"),
                Arguments.of("John", "John"),
                // 인코딩된 길이가 아니라 실제 이름 길이로 64자를 센다
                Arguments.of(encode("가".repeat(70)), "가".repeat(64)),
                // 인코딩 형식이 아니면 그대로 둔다
                Arguments.of("100%", "100%"),
                Arguments.of("", "구매고객"),
                Arguments.of(null, "구매고객"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("주문 식별자는 작성자 본인 응답에만 담기고 타인·비로그인 응답에서는 null 이다")
    void orderIdentifiersAreReturnedOnlyToAuthor() throws Exception {
        given(orderReviewClient.checkEligibility(901L, "owner", productId))
                .willReturn(new EligibilityCheck(true, 9010L, 901L, productId, null));

        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "owner")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemId\":901,\"rating\":5,\"content\":\"좋아요\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mine").value(true))
                .andExpect(jsonPath("$.orderId").value(9010))
                .andExpect(jsonPath("$.orderItemId").value(901));

        mockMvc.perform(get("/api/products/{id}/reviews", productId))
                .andExpect(jsonPath("$.items[0].mine").value(false))
                .andExpect(jsonPath("$.items[0].orderId").value(nullValue()))
                .andExpect(jsonPath("$.items[0].orderItemId").value(nullValue()));
        mockMvc.perform(get("/api/products/{id}/reviews", productId).header("X-User-Id", "other"))
                .andExpect(jsonPath("$.items[0].mine").value(false))
                .andExpect(jsonPath("$.items[0].orderId").value(nullValue()))
                .andExpect(jsonPath("$.items[0].orderItemId").value(nullValue()));

        mockMvc.perform(get("/api/products/{id}/reviews", productId).header("X-User-Id", "owner"))
                .andExpect(jsonPath("$.items[0].orderId").value(9010))
                .andExpect(jsonPath("$.items[0].orderItemId").value(901));
        mockMvc.perform(get("/api/reviews/me").header("X-User-Id", "owner"))
                .andExpect(jsonPath("$[0].mine").value(true))
                .andExpect(jsonPath("$[0].orderId").value(9010))
                .andExpect(jsonPath("$[0].orderItemId").value(901));
    }

    @Test
    @DisplayName("공개 리뷰 목록은 비로그인으로 조회 가능하고 작성·집계·중복차단·삭제가 평점에 반영된다")
    void createListDuplicateAndDeleteUpdateProductRating() throws Exception {
        // 초기 빈 목록 (비로그인 허용)
        mockMvc.perform(get("/api/products/{id}/reviews", productId))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "0"))
                .andExpect(jsonPath("$.reviewCount").value(0))
                .andExpect(jsonPath("$.items.length()").value(0));

        // 1번 리뷰(5점) 작성
        given(orderReviewClient.checkEligibility(101L, "user-1", productId))
                .willReturn(new EligibilityCheck(true, 1001L, 101L, productId, null));

        String res1 = mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-1")
                        .header("X-User-Name", "홍길동")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 101, "rating": 5, "content": "배송 빠르고 좋습니다."}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.rating").value(5))
                .andExpect(jsonPath("$.authorDisplayName").value("홍길동"))
                .andReturn().getResponse().getContentAsString();
        long review1Id = objectMapper.readTree(res1).get("id").asLong();

        // 같은 orderItemId 중복 작성 -> 409 Conflict
        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 101, "rating": 4, "content": "중복 시도"}
                                """))
                .andExpect(status().isConflict());

        // 2번 리뷰(4점) 작성 -> 평균 (5+4)/2 = 4.5, count = 2
        given(orderReviewClient.checkEligibility(102L, "user-2", productId))
                .willReturn(new EligibilityCheck(true, 1002L, 102L, productId, null));

        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 102, "rating": 4, "content": "만족합니다."}
                                """))
                .andExpect(status().isCreated());

        Product afterTwo = productRepository.findById(productId).orElseThrow();
        assertThat(afterTwo.getReviewCount()).isEqualTo(2);
        assertThat(afterTwo.getRatingAvg()).isEqualByComparingTo(new BigDecimal("4.5"));

        // 내 리뷰 목록
        mockMvc.perform(get("/api/reviews/me").header("X-User-Id", "user-1"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(review1Id));

        // 타인이 삭제 시도 -> 404 Not Found (403 금지)
        mockMvc.perform(delete("/api/reviews/{id}", review1Id)
                        .header("X-User-Id", "user-2"))
                .andExpect(status().isNotFound());

        // 본인이 삭제 -> 204, 평균 4.0 / count 1 로 재집계
        mockMvc.perform(delete("/api/reviews/{id}", review1Id)
                        .header("X-User-Id", "user-1"))
                .andExpect(status().isNoContent());

        Product afterDelete = productRepository.findById(productId).orElseThrow();
        assertThat(afterDelete.getReviewCount()).isEqualTo(1);
        assertThat(afterDelete.getRatingAvg()).isEqualByComparingTo(new BigDecimal("4.0"));
    }

    @Test
    @DisplayName("작성 가능 목록에서 이미 작성한 orderItemId 는 제외되고 미구매 작성은 403 거부된다")
    void eligibleListExcludesAlreadyReviewedAndIneligibleReturns403() throws Exception {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        given(orderReviewClient.listEligibleItems("user-1", productId))
                .willReturn(List.of(
                        new EligibleOrderItem(2001L, 201L, productId, 1L, now, now.minusDays(1)),
                        new EligibleOrderItem(2002L, 202L, productId, 1L, now, now.minusDays(2))));
        given(orderReviewClient.checkEligibility(201L, "user-1", productId))
                .willReturn(new EligibilityCheck(true, 2001L, 201L, productId, null));
        given(orderReviewClient.checkEligibility(999L, "user-1", productId))
                .willReturn(new EligibilityCheck(false, null, 999L, productId, "NOT_DELIVERED"));

        // 201 작성
        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 201, "rating": 5, "content": "좋아요"}
                                """))
                .andExpect(status().isCreated());

        // 작성 가능 목록에는 202 만 남아야 함
        mockMvc.perform(get("/api/products/{id}/reviews/eligible", productId)
                        .header("X-User-Id", "user-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].orderItemId").value(202));

        // 배송 미완료 건 작성 시도 -> 403
        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 999, "rating": 5, "content": "미배송 작성"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("동일 사용자 중복 신고는 멱등 처리되고 관리자 숨김/복구가 평점과 감사 로그에 반영된다")
    void idempotentReportAndAdminVisibilityModerationWithAuditLog() throws Exception {
        given(orderReviewClient.checkEligibility(anyLong(), anyString(), anyLong()))
                .willReturn(new EligibilityCheck(true, 3001L, 301L, productId, null));

        String res = mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 301, "rating": 2, "content": "별로입니다."}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode created = objectMapper.readTree(res);
        long reviewId = created.get("id").asLong();

        // 같은 사용자 2회 신고 -> count=1 유지, 두 번째는 alreadyReported=true
        mockMvc.perform(post("/api/reviews/{id}/report", reviewId)
                        .header("X-User-Id", "reporter-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason": "광고성 게시물"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reportCount").value(1))
                .andExpect(jsonPath("$.alreadyReported").value(false));

        mockMvc.perform(post("/api/reviews/{id}/report", reviewId)
                        .header("X-User-Id", "reporter-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason": "광고성 게시물"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reportCount").value(1))
                .andExpect(jsonPath("$.alreadyReported").value(true));

        // 비인증 관리자 API 호출 -> 403
        mockMvc.perform(get("/api/admin/reviews"))
                .andExpect(status().isForbidden());

        // PRODUCT_MANAGER 토큰으로 신고 리뷰 조회 및 숨김
        given(adminJwtVerifier.verify("pm-token"))
                .willReturn(new AdminPrincipal("staff-pm-1", "pm@posselect.com", Set.of("PRODUCT_MANAGER")));

        mockMvc.perform(get("/api/admin/reviews")
                        .param("reportedOnly", "true")
                        .header("Authorization", "Bearer pm-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(reviewId))
                .andExpect(jsonPath("$[0].reportCount").value(1));

        // 숨김 처리 -> 상품 reviewCount=0, ratingAvg=null, 공개 목록에서 제외
        mockMvc.perform(patch("/api/admin/reviews/{id}/visibility", reviewId)
                        .header("Authorization", "Bearer pm-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "HIDDEN", "reason": "스팸"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HIDDEN"))
                .andExpect(jsonPath("$.hiddenReason").value("스팸"));

        Product hiddenProduct = productRepository.findById(productId).orElseThrow();
        assertThat(hiddenProduct.getReviewCount()).isEqualTo(0);
        assertThat(hiddenProduct.getRatingAvg()).isNull();

        // 복구 처리 -> 상품 reviewCount=1, ratingAvg=2.0
        mockMvc.perform(patch("/api/admin/reviews/{id}/visibility", reviewId)
                        .header("Authorization", "Bearer pm-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "VISIBLE", "reason": "오신고 확인"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VISIBLE"));

        Product restoredProduct = productRepository.findById(productId).orElseThrow();
        assertThat(restoredProduct.getReviewCount()).isEqualTo(1);
        assertThat(restoredProduct.getRatingAvg()).isEqualByComparingTo(new BigDecimal("2.0"));

        // 감사 로그 확인
        List<AdminAuditLog> audits = auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(
                "REVIEW", String.valueOf(reviewId));
        assertThat(audits).extracting(AdminAuditLog::getAction)
                .containsExactlyInAnyOrder("REVIEW_HIDE", "REVIEW_UNHIDE");
        assertThat(audits).allSatisfy(a -> assertThat(a.getActorSub()).isEqualTo("staff-pm-1"));
    }

    @Test
    @DisplayName("비공개 상품의 리뷰 조회는 비직원에게 404 를 반환하고, STAFF(PRODUCT_MANAGER) 는 조회 가능하다 (product.api#177)")
    void hiddenProductReviewsReturn404ForAnonymous() throws Exception {
        String originalStatus = jdbc.queryForObject("SELECT status FROM products WHERE id = ?", String.class, productId);
        var productCache = cacheManager.getCache(CacheNames.PRODUCT);
        try {
            jdbc.update("UPDATE products SET status = 'DRAFT' WHERE id = ?", productId);
            if (productCache != null) {
                productCache.evict(productId);
            }
            mockMvc.perform(get("/api/products/{id}/reviews", productId))
                    .andExpect(status().isNotFound());

            given(adminJwtVerifier.verify("pm-token"))
                    .willReturn(new AdminPrincipal("staff-pm-1", "pm@posselect.com", Set.of("PRODUCT_MANAGER")));
            mockMvc.perform(get("/api/products/{id}/reviews", productId)
                            .header("Authorization", "Bearer pm-token"))
                    .andExpect(status().isOk());
        } finally {
            jdbc.update("UPDATE products SET status = ? WHERE id = ?", originalStatus, productId);
            if (productCache != null) {
                productCache.evict(productId);
            }
        }
    }

    @Test
    @DisplayName("요청 본문의 authorDisplayName 위조를 무시하고 X-User-Name 헤더만 신뢰한다 (product.api#177)")
    void ignoresUntrustedAuthorDisplayNameInRequestBody() throws Exception {
        given(orderReviewClient.checkEligibility(777L, "user-777", productId))
                .willReturn(new EligibilityCheck(true, 7770L, 777L, productId, null));

        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-777")
                        .header("X-User-Name", encode("일반고객"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 777, "rating": 5, "content": "진짜 구매자", "authorDisplayName": "관리자"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authorDisplayName").value("일반고객"));

        given(orderReviewClient.checkEligibility(778L, "user-778", productId))
                .willReturn(new EligibilityCheck(true, 7780L, 778L, productId, null));

        mockMvc.perform(post("/api/products/{id}/reviews", productId)
                        .header("X-User-Id", "user-778")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderItemId": 778, "rating": 5, "content": "사칭 시도", "authorDisplayName": "공식판매자"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authorDisplayName").value("구매고객"));
    }

    @Test
    @DisplayName("리뷰 정렬(latest/rating_desc/rating_asc), 별점 필터(1~5) 및 전체 별점 분포 ratingCounts 반환 (product.api#177)")
    void supportsSortRatingFilterAndRatingCounts() throws Exception {
        given(orderReviewClient.checkEligibility(801L, "u1", productId))
                .willReturn(new EligibilityCheck(true, 8010L, 801L, productId, null));
        given(orderReviewClient.checkEligibility(802L, "u2", productId))
                .willReturn(new EligibilityCheck(true, 8020L, 802L, productId, null));
        given(orderReviewClient.checkEligibility(803L, "u3", productId))
                .willReturn(new EligibilityCheck(true, 8030L, 803L, productId, null));

        mockMvc.perform(post("/api/products/{id}/reviews", productId).header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemId\":801,\"rating\":2,\"content\":\"보통 이하\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/products/{id}/reviews", productId).header("X-User-Id", "u2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemId\":802,\"rating\":5,\"content\":\"최고\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/products/{id}/reviews", productId).header("X-User-Id", "u3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderItemId\":803,\"rating\":5,\"content\":\"만족\"}"))
                .andExpect(status().isCreated());

        // rating_asc -> 2점 먼저
        mockMvc.perform(get("/api/products/{id}/reviews", productId).param("sort", "rating_asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].rating").value(2))
                .andExpect(jsonPath("$.items[1].rating").value(5))
                .andExpect(jsonPath("$.ratingCounts['1']").value(0))
                .andExpect(jsonPath("$.ratingCounts['2']").value(1))
                .andExpect(jsonPath("$.ratingCounts['3']").value(0))
                .andExpect(jsonPath("$.ratingCounts['4']").value(0))
                .andExpect(jsonPath("$.ratingCounts['5']").value(2));

        // rating=5 필터에도 ratingCounts 는 전체 분포(2점 포함) 유지
        mockMvc.perform(get("/api/products/{id}/reviews", productId).param("rating", "5").param("sort", "rating_desc"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.ratingCounts['2']").value(1))
                .andExpect(jsonPath("$.ratingCounts['5']").value(2));

        // 잘못된 sort / rating -> 400
        mockMvc.perform(get("/api/products/{id}/reviews", productId).param("sort", "popular"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/products/{id}/reviews", productId).param("rating", "6"))
                .andExpect(status().isBadRequest());
    }
}
