package com.dh.product.service.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.AdminJwtVerifier;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;
import com.dh.product.config.PartnerJwtVerifier;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductReview;
import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;
import com.dh.product.domain.SellerType;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductReviewRepository;
import com.dh.product.repository.SellerRepository;

/**
 * 리뷰 수정·도움이 돼요 멱등 투표·판매자/관리자 공식 답글 통합 테스트 (gateway#465).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "app.cors-allowed-origin-pattern=https://*.posselect.com"
})
class ReviewReplyHelpfulIntegrationTest {

    private static final DockerImageName PGVECTOR_IMAGE =
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(PGVECTOR_IMAGE)
            .withStartupTimeout(Duration.ofMinutes(3));

    @TestConfiguration
    static class LocalCacheConfig {
        @Bean
        @Primary
        CacheManager testCacheManager() {
            return new ConcurrentMapCacheManager(
                    CacheNames.PRODUCT, CacheNames.MAIN_BEST, CacheNames.MAIN_NEW,
                    CacheNames.MAIN_BY_CATEGORY, CacheNames.MAIN_BANNERS);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SellerRepository sellerRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductReviewRepository reviewRepository;

    @MockitoBean private AdminJwtVerifier adminJwtVerifier;
    @MockitoBean private PartnerJwtVerifier partnerJwtVerifier;

    private Long productId;
    private ProductReview review;

    @BeforeEach
    void setUp() {
        Long categoryId = jdbc.queryForObject("SELECT id FROM categories ORDER BY id ASC LIMIT 1", Long.class);
        Long sellerAId = insertSeller("rev-a-" + System.nanoTime());
        Long sellerBId = insertSeller("rev-b-" + System.nanoTime());

        productId = jdbc.queryForObject("""
                INSERT INTO products (category_id, seller_id, name, description, status, free_shipping, rating_avg, review_count, created_at, updated_at)
                VALUES (?, ?, '리뷰 상품', '설명', 'LIVE', FALSE, 5.0, 1, NOW(), NOW())
                RETURNING id
                """, Long.class, categoryId, sellerAId);

        review = reviewRepository.saveAndFlush(new ProductReview(
                productId, 100L, System.nanoTime(), "author-sub", "김고객", (short) 5, "아주 만족스러운 상품입니다."));

        when(partnerJwtVerifier.verify("partner-a"))
                .thenReturn(new PartnerPrincipal("sub-a", "pa@example.com", sellerAId));
        when(partnerJwtVerifier.verify("partner-b"))
                .thenReturn(new PartnerPrincipal("sub-b", "pb@example.com", sellerBId));
        when(adminJwtVerifier.verify("pm-token"))
                .thenReturn(new AdminPrincipal("pm-sub", "pm@example.com", Set.of("PRODUCT_MANAGER")));
    }

    private Long insertSeller(String tag) {
        Seller seller = new Seller();
        seller.setName("판매자 " + tag);
        seller.setBusinessRegistrationNo("323-45-" + String.format("%05d", Math.abs(tag.hashCode()) % 100000));
        seller.setRepresentativeName("대표자");
        seller.setAddress("서울시 종로구");
        seller.setPhone("010-2222-3333");
        seller.setEmail(tag + "@seller.test");
        seller.setStatus(SellerStatus.ACTIVE);
        seller.setType(SellerType.SELLER);
        return sellerRepository.saveAndFlush(seller).getId();
    }

    @Test
    void editHelpfulAndOfficialReplyEndToEnd() throws Exception {
        // 타인 수정 시 404
        mockMvc.perform(put("/api/reviews/" + review.getId())
                        .header("X-User-Id", "other-sub")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":2,\"content\":\"타인 수정 시도 테스트 문장입니다.\"}"))
                .andExpect(status().isNotFound());

        // 본인 수정 시 평점 재계산
        mockMvc.perform(put("/api/reviews/" + review.getId())
                        .header("X-User-Id", "author-sub")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":3,\"content\":\"수정된 리뷰 본문 내용입니다.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rating").value(3))
                .andExpect(jsonPath("$.mine").value(true));

        Product refreshed = productRepository.findById(productId).orElseThrow();
        assertThat(refreshed.getRatingAvg()).isEqualByComparingTo("3.0");

        // 본인 리뷰 도움이 돼요 409
        mockMvc.perform(post("/api/reviews/" + review.getId() + "/helpful")
                        .header("X-User-Id", "author-sub"))
                .andExpect(status().isConflict());

        // 타인 도움이 돼요 멱등 2회 호출 -> 1 유지
        mockMvc.perform(post("/api/reviews/" + review.getId() + "/helpful")
                        .header("X-User-Id", "reader-sub"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.helpfulCount").value(1))
                .andExpect(jsonPath("$.helpfulByMe").value(true));

        mockMvc.perform(post("/api/reviews/" + review.getId() + "/helpful")
                        .header("X-User-Id", "reader-sub"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.helpfulCount").value(1));

        // 조회 시 helpfulByMe=true 확인
        mockMvc.perform(get("/api/products/" + productId + "/reviews")
                        .header("X-User-Id", "reader-sub"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].helpfulCount").value(1))
                .andExpect(jsonPath("$.items[0].helpfulByMe").value(true))
                .andExpect(jsonPath("$.items[0].mine").value(false));

        // 취소 2회 호출 -> 0 유지
        mockMvc.perform(delete("/api/reviews/" + review.getId() + "/helpful")
                        .header("X-User-Id", "reader-sub"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.helpfulCount").value(0))
                .andExpect(jsonPath("$.helpfulByMe").value(false));

        mockMvc.perform(delete("/api/reviews/" + review.getId() + "/helpful")
                        .header("X-User-Id", "reader-sub"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.helpfulCount").value(0));

        // 타 판매자 답글 404
        mockMvc.perform(put("/api/partner/reviews/" + review.getId() + "/reply")
                        .header("Authorization", "Bearer partner-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"타 판매자 답글\"}"))
                .andExpect(status().isNotFound());

        // 본인 판매자 목록/답글 등록
        mockMvc.perform(get("/api/partner/reviews")
                        .header("Authorization", "Bearer partner-a"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Total-Count"))
                .andExpect(jsonPath("$[0].id").value(review.getId()));

        mockMvc.perform(put("/api/partner/reviews/" + review.getId() + "/reply")
                        .header("Authorization", "Bearer partner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"감사합니다. 판매자 공식 답글입니다.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replyAuthorType").value("SELLER"));

        // 관리자 답글로 변경 후 파트너 삭제 시도 시 409
        mockMvc.perform(put("/api/admin/reviews/" + review.getId() + "/reply")
                        .header("Authorization", "Bearer pm-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"관리자 공식 답글입니다.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replyAuthorType").value("ADMIN"));

        mockMvc.perform(delete("/api/partner/reviews/" + review.getId() + "/reply")
                        .header("Authorization", "Bearer partner-a"))
                .andExpect(status().isConflict());

        // 관리자 답글 삭제 204
        mockMvc.perform(delete("/api/admin/reviews/" + review.getId() + "/reply")
                        .header("Authorization", "Bearer pm-token"))
                .andExpect(status().isNoContent());
    }
}
