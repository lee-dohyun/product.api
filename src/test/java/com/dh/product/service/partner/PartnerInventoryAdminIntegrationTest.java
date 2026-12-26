package com.dh.product.service.partner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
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
import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;
import com.dh.product.domain.SellerType;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.SellerRepository;
import com.dh.product.service.AuthApiClient;
import com.dh.product.service.AuthApiClient.NotificationResult;

/**
 * 파트너 LIVE 재고 수정/일시중지/재개/DRAFT 삭제 및 관리자 재고 필터/입출고 이력 통합 테스트 (gateway#464).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "app.cors-allowed-origin-pattern=https://*.posselect.com"
})
class PartnerInventoryAdminIntegrationTest {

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

    @MockitoBean private AdminJwtVerifier adminJwtVerifier;
    @MockitoBean private PartnerJwtVerifier partnerJwtVerifier;
    @MockitoBean private AuthApiClient authApiClient;

    private Long liveProductId;
    private Long liveVariantId;
    private Long draftProductId;
    private Long submittedDraftId;

    @BeforeEach
    void setUp() {
        when(authApiClient.createNotification(anyString(), anyString(), anyString(), any(), anyString(), anyString()))
                .thenReturn(NotificationResult.CREATED);

        Long categoryId = jdbc.queryForObject("SELECT id FROM categories ORDER BY id ASC LIMIT 1", Long.class);
        Long sellerAId = insertSeller("inv-a-" + System.nanoTime());
        Long sellerBId = insertSeller("inv-b-" + System.nanoTime());

        liveProductId = insertProduct(categoryId, sellerAId, "라이브 상품", "LIVE");
        liveVariantId = insertVariantAndInventory(liveProductId, "SKU-LIVE-" + System.nanoTime(), 0);

        draftProductId = insertProduct(categoryId, sellerAId, "임시저장 상품", "DRAFT");
        insertVariantAndInventory(draftProductId, "SKU-DRAFT-" + System.nanoTime(), 3);

        submittedDraftId = insertProduct(categoryId, sellerAId, "심사중 상품", "DRAFT");
        insertVariantAndInventory(submittedDraftId, "SKU-SUB-" + System.nanoTime(), 10);
        jdbc.update("""
                INSERT INTO product_submissions (product_id, seller_id, status, submitted_by, created_at, updated_at)
                VALUES (?, ?, 'SUBMITTED', 'partner-a@example.com', NOW(), NOW())
                """, submittedDraftId, sellerAId);

        when(partnerJwtVerifier.verify("partner-a"))
                .thenReturn(new PartnerPrincipal("sub-a", "partner-a@example.com", sellerAId));
        when(partnerJwtVerifier.verify("partner-b"))
                .thenReturn(new PartnerPrincipal("sub-b", "partner-b@example.com", sellerBId));
        when(adminJwtVerifier.verify("pm-token"))
                .thenReturn(new AdminPrincipal("pm-sub", "pm@example.com", Set.of("PRODUCT_MANAGER")));
        when(adminJwtVerifier.verify("om-token"))
                .thenReturn(new AdminPrincipal("om-sub", "om@example.com", Set.of("ORDER_MANAGER")));
    }

    private Long insertSeller(String tag) {
        Seller seller = new Seller();
        seller.setName("파트너 " + tag);
        seller.setBusinessRegistrationNo("223-45-" + String.format("%05d", Math.abs(tag.hashCode()) % 100000));
        seller.setRepresentativeName("대표자");
        seller.setAddress("서울시 중구");
        seller.setPhone("010-1234-5678");
        seller.setEmail(tag + "@seller.test");
        seller.setStatus(SellerStatus.ACTIVE);
        seller.setType(SellerType.SELLER);
        return sellerRepository.saveAndFlush(seller).getId();
    }

    private Long insertProduct(Long categoryId, Long sellerId, String name, String status) {
        return jdbc.queryForObject("""
                INSERT INTO products (category_id, seller_id, name, description, status, free_shipping, review_count, created_at, updated_at)
                VALUES (?, ?, ?, '설명', ?, FALSE, 0, NOW(), NOW())
                RETURNING id
                """, Long.class, categoryId, sellerId, name, status);
    }

    private Long insertVariantAndInventory(Long productId, String sku, int qty) {
        Long variantId = jdbc.queryForObject("""
                INSERT INTO product_variants (product_id, sku, price, active, created_at, updated_at)
                VALUES (?, ?, ?, TRUE, NOW(), NOW())
                RETURNING id
                """, Long.class, productId, sku, BigDecimal.valueOf(10000));
        jdbc.update("""
                INSERT INTO inventories (variant_id, quantity, version, created_at, updated_at)
                VALUES (?, ?, 0, NOW(), NOW())
                """, variantId, qty);
        return variantId;
    }

    @Test
    void partnerCanUpdateLiveStockPauseResumeAndCannotTouchOtherSeller() throws Exception {
        // 재고 수정 0 -> 4 (LOW_STOCK)
        mockMvc.perform(patch("/api/partner/products/" + liveProductId
                        + "/variants/" + liveVariantId + "/stock")
                        .header("Authorization", "Bearer partner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stockQuantity\":4,\"reason\":\"긴급 입고\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(4));

        // 타 판매자 접근 시 404
        mockMvc.perform(patch("/api/partner/products/" + liveProductId
                        + "/variants/" + liveVariantId + "/stock")
                        .header("Authorization", "Bearer partner-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stockQuantity\":99}"))
                .andExpect(status().isNotFound());

        // LIVE -> PAUSED -> LIVE
        mockMvc.perform(patch("/api/partner/products/" + liveProductId + "/status")
                        .header("Authorization", "Bearer partner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PAUSED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));

        mockMvc.perform(patch("/api/partner/products/" + liveProductId + "/status")
                        .header("Authorization", "Bearer partner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"LIVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LIVE"));

        // DRAFT -> LIVE 직접 전환 불가(409)
        mockMvc.perform(patch("/api/partner/products/" + draftProductId + "/status")
                        .header("Authorization", "Bearer partner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"LIVE\"}"))
                .andExpect(status().isConflict());

        // 심사중 DRAFT 삭제 불가(409)
        mockMvc.perform(delete("/api/partner/products/" + submittedDraftId)
                        .header("Authorization", "Bearer partner-a"))
                .andExpect(status().isConflict());

        // 일반 DRAFT 삭제 성공(204)
        mockMvc.perform(delete("/api/partner/products/" + draftProductId)
                        .header("Authorization", "Bearer partner-a"))
                .andExpect(status().isNoContent());
        assertThat(productRepository.existsById(draftProductId)).isFalse();

        // 관리자 stockFilter & 입출고 이력 조회 (PRODUCT_MANAGER 허용, ORDER_MANAGER 403)
        String manageBody = mockMvc.perform(get("/api/products/manage")
                        .param("status", "LIVE")
                        .param("stockFilter", "LOW_OR_OUT")
                        .header("Authorization", "Bearer pm-token"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Total-Count"))
                .andReturn().getResponse().getContentAsString();
        assertThat(manageBody)
                .as("manage response for liveProductId=%s", liveProductId)
                .contains("\"id\":" + liveProductId)
                .contains("\"lowStockVariantCount\":1");

        mockMvc.perform(get("/api/admin/inventory/transactions")
                        .param("productId", String.valueOf(liveProductId))
                        .header("Authorization", "Bearer pm-token"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Total-Count"))
                .andExpect(jsonPath("$[0].type").value("ADJUSTMENT"))
                .andExpect(jsonPath("$[0].quantityChange").value(4));

        mockMvc.perform(get("/api/admin/inventory/transactions")
                        .header("Authorization", "Bearer om-token"))
                .andExpect(status().isForbidden());
    }
}
