package com.dh.product.service.restock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.CacheNames;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;
import com.dh.product.domain.SellerType;
import com.dh.product.dto.InventoryDtos.DeductItem;
import com.dh.product.dto.InventoryDtos.RestoreItem;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.repository.SellerRepository;
import com.dh.product.service.AuthApiClient;
import com.dh.product.service.AuthApiClient.NotificationResult;
import com.dh.product.service.InventoryDeductor;
import com.dh.product.service.InventoryService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 재입고 알림 E2E 통합 테스트 (gateway#462).
 *
 * <p>실제 PostgreSQL(V34 마이그레이션)에서 멱등 신청(201 -> 200, 1건), 재고 있음(409),
 * 취소(204), 재고 {@code 0 -> >0} 커밋 후 알림 발송 및 {@code NOTIFIED} 전이,
 * 트랜잭션 롤백 시 미발송, 복원({@code restoreOnce}) 트리거를 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RestockAlertIntegrationTest {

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
    private ProductVariantRepository variantRepository;

    @Autowired
    private SellerRepository sellerRepository;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private InventoryDeductor inventoryDeductor;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @MockitoBean
    private AuthApiClient authApiClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Long liveProductId;
    private Long outOfStockVariantId;
    private Long inStockVariantId;
    private Long inactiveVariantId;
    private Long draftVariantId;
    private String outOfStockSku;

    @BeforeEach
    void setUp() {
        reset(authApiClient);
        jdbc.update("DELETE FROM restock_alerts");
        jdbc.update("DELETE FROM inventory_transactions");

        Long categoryId = jdbc.queryForObject("SELECT id FROM categories ORDER BY id ASC LIMIT 1", Long.class);
        Seller seller = new Seller();
        seller.setName("재입고 판매자");
        seller.setBusinessRegistrationNo("987-65-43210");
        seller.setRepresentativeName("대표자");
        seller.setAddress("서울시 서초구");
        seller.setPhone("010-1111-2222");
        seller.setEmail("restock@seller.test");
        seller.setStatus(SellerStatus.ACTIVE);
        seller.setType(SellerType.SELLER);
        Long sellerId = sellerRepository.saveAndFlush(seller).getId();

        liveProductId = insertProduct(categoryId, sellerId, "재입고 테스트 상품", "LIVE");
        Long draftProductId = insertProduct(categoryId, sellerId, "비공개 상품", "DRAFT");

        String suffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        outOfStockVariantId = insertVariantWithStock(liveProductId, "SKU-OOS-" + suffix, true, 0);
        inStockVariantId = insertVariantWithStock(liveProductId, "SKU-IN-" + suffix, true, 5);
        inactiveVariantId = insertVariantWithStock(liveProductId, "SKU-OFF-" + suffix, false, 0);
        draftVariantId = insertVariantWithStock(draftProductId, "SKU-DRAFT-" + suffix, true, 0);
        outOfStockSku = "SKU-OOS-" + suffix;

        given(authApiClient.createNotification(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(NotificationResult.CREATED);
    }

    private Long insertProduct(Long categoryId, Long sellerId, String name, String status) {
        return jdbc.queryForObject("""
                INSERT INTO products (category_id, seller_id, name, description, status, free_shipping, review_count, created_at, updated_at)
                VALUES (?, ?, ?, '설명', ?, FALSE, 0, NOW(), NOW())
                RETURNING id
                """, Long.class, categoryId, sellerId, name, status);
    }

    private Long insertVariantWithStock(Long productId, String sku, boolean active, int qty) {
        Long variantId = jdbc.queryForObject("""
                INSERT INTO product_variants (product_id, sku, price, active, created_at, updated_at)
                VALUES (?, ?, 10000, ?, NOW(), NOW())
                RETURNING id
                """, Long.class, productId, sku, active);
        jdbc.update("""
                INSERT INTO inventories (variant_id, quantity, version, created_at, updated_at)
                VALUES (?, ?, 0, NOW(), NOW())
                """, variantId, qty);
        return variantId;
    }

    @Test
    @DisplayName("멱등 신청(201->200), 재고있음 409, 비활성 409, 비공개 404, 조회·취소가 동작한다")
    void subscribeCancelAndQuery() throws Exception {
        // 미인증 신청 -> 401
        mockMvc.perform(post("/api/restock-alerts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isUnauthorized());

        // 재고 있음 -> 409
        mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + inStockVariantId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$").value("재고가 있는 상품은 재입고 알림을 신청할 수 없습니다."));

        // 비활성 옵션 -> 409
        mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + inactiveVariantId + "}"))
                .andExpect(status().isConflict());

        // 비공개 상품 -> 404
        mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + draftVariantId + "}"))
                .andExpect(status().isNotFound());

        // 1차 신청 -> 201
        MvcResult first = mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn();
        String firstId = readId(first);

        // 2차 중복 신청 -> 200, 동일 publicId, DB 1건
        mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(firstId));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM restock_alerts", Integer.class)).isEqualTo(1);

        // 상품별 구독 조회: 비로그인 [], 로그인 [variantId]
        mockMvc.perform(get("/api/restock-alerts/products/{id}", liveProductId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribedVariantIds").isEmpty());

        mockMvc.perform(get("/api/restock-alerts/products/{id}", liveProductId)
                        .header("X-User-Id", "u1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribedVariantIds[0]").value(outOfStockVariantId));

        // 내 알림 목록
        mockMvc.perform(get("/api/restock-alerts/me").header("X-User-Id", "u1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(firstId))
                .andExpect(jsonPath("$[0].productName").value("재입고 테스트 상품"))
                .andExpect(jsonPath("$[0].sku").value(outOfStockSku));

        // 취소 2회 (멱등 204)
        mockMvc.perform(delete("/api/restock-alerts/variants/{v}", outOfStockVariantId)
                        .header("X-User-Id", "u1"))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/restock-alerts/variants/{v}", outOfStockVariantId)
                        .header("X-User-Id", "u1"))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject(
                "SELECT status FROM restock_alerts WHERE public_id = ?::uuid",
                String.class, firstId)).isEqualTo("CANCELLED");

        // 취소 후 재신청 가능 (부분 유니크 인덱스)
        mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("재고 0->5 커밋 시 알림이 1회 발송되고 NOTIFIED로 전이되며, 롤백 시 미발송된다")
    void adjustToTriggersAfterCommitOnly() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u-notify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        String alertId = readId(created);

        // 트랜잭션 롤백 -> 알림 호출 안 됨, 상태 ACTIVE 유지
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            ProductVariant variant = variantRepository.findAllByIdWithProduct(List.of(outOfStockVariantId)).getFirst();
            inventoryService.adjustTo(variant, 5);
            throw new RuntimeException("force rollback");
        })).hasMessage("force rollback");

        verifyNoInteractions(authApiClient);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM restock_alerts WHERE public_id = ?::uuid",
                String.class, alertId)).isEqualTo("ACTIVE");

        // 정상 커밋 (0 -> 5) -> 알림 1회 발송 + NOTIFIED
        transactionTemplate.executeWithoutResult(status -> {
            ProductVariant variant = variantRepository.findAllByIdWithProduct(List.of(outOfStockVariantId)).getFirst();
            inventoryService.adjustTo(variant, 5);
        });

        verify(authApiClient, times(1)).createNotification(
                eq("u-notify"),
                eq("RESTOCK_ALERT"),
                eq("재입고 알림"),
                contains("재입고 테스트 상품"),
                eq("https://product.posselect.com/products/" + liveProductId),
                eq("restock-alert:" + alertId));

        String statusAfter = jdbc.queryForObject(
                "SELECT status FROM restock_alerts WHERE public_id = ?::uuid",
                String.class, alertId);
        assertThat(statusAfter).isEqualTo("NOTIFIED");

        // 5 -> 10 (0 출발 아님) -> 추가 호출 없음
        transactionTemplate.executeWithoutResult(status -> {
            ProductVariant variant = variantRepository.findAllByIdWithProduct(List.of(outOfStockVariantId)).getFirst();
            inventoryService.adjustTo(variant, 10);
        });
        verify(authApiClient, times(1)).createNotification(
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("주문 복원(0->3)도 커밋 후 알림을 발송하고, 알림 FAILED 시 ACTIVE를 유지한다")
    void restoreOnceTriggersAndFailureKeepsActive() throws Exception {
        // 재고 3 -> 주문 차감 3 -> 0
        transactionTemplate.executeWithoutResult(status -> {
            ProductVariant variant = variantRepository.findAllByIdWithProduct(List.of(outOfStockVariantId)).getFirst();
            inventoryService.adjustTo(variant, 3);
        });
        inventoryDeductor.deductOnce(99001L, List.of(new DeductItem(outOfStockVariantId, 3)));

        MvcResult created = mockMvc.perform(post("/api/restock-alerts")
                        .header("X-User-Id", "u-restore")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"variantId\":" + outOfStockVariantId + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        String alertId = readId(created);

        // 1차 복원 시 auth.api FAILED -> 재고 복원은 성공하고 알림 상태는 ACTIVE 유지
        given(authApiClient.createNotification(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(NotificationResult.FAILED);

        inventoryDeductor.restoreOnce(99001L, List.of(new RestoreItem(outOfStockVariantId, 3)));

        assertThat(jdbc.queryForObject(
                "SELECT quantity FROM inventories WHERE variant_id = ?",
                Integer.class, outOfStockVariantId)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM restock_alerts WHERE public_id = ?::uuid",
                String.class, alertId)).isEqualTo("ACTIVE");

        // 다시 차감(0) 후 복원 성공 -> 알림 CREATED -> NOTIFIED
        inventoryDeductor.deductOnce(99002L, List.of(new DeductItem(outOfStockVariantId, 3)));
        given(authApiClient.createNotification(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(NotificationResult.CREATED);

        inventoryDeductor.restoreOnce(99002L, List.of(new RestoreItem(outOfStockVariantId, 3)));

        assertThat(jdbc.queryForObject(
                "SELECT status FROM restock_alerts WHERE public_id = ?::uuid",
                String.class, alertId)).isEqualTo("NOTIFIED");
    }

    private String readId(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return node.get("id").asText();
    }
}
