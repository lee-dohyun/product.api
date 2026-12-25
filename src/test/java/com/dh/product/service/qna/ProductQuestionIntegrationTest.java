package com.dh.product.service.qna;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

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
import com.dh.product.repository.SellerRepository;
import com.dh.product.service.AuthApiClient;
import com.dh.product.service.AuthApiClient.NotificationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 상품 Q&amp;A 게시판 E2E 통합 테스트 (gateway#461).
 *
 * <p>실제 PostgreSQL(V33 마이그레이션)에서 비밀글 마스킹, 소유자 삭제 404/답변완료 409,
 * 관리자 RBAC, 파트너 판매자 격리(타 판매자 404), 감사 로그 및 커밋 후 알림 호출을 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ProductQuestionIntegrationTest {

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
    private SellerRepository sellerRepository;

    @MockitoBean
    private AuthApiClient authApiClient;

    @MockitoBean
    private AdminJwtVerifier adminJwtVerifier;

    @MockitoBean
    private PartnerJwtVerifier partnerJwtVerifier;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private Long sellerAId;
    private Long sellerBId;
    private Long productAId;
    private Long productBId;
    private Long draftProductId;

    @BeforeEach
    void setUp() {
        reset(authApiClient, adminJwtVerifier, partnerJwtVerifier);
        jdbc.update("DELETE FROM product_questions");
        jdbc.update("DELETE FROM admin_audit_logs");

        Long categoryId = jdbc.queryForObject("SELECT id FROM categories ORDER BY id ASC LIMIT 1", Long.class);

        sellerAId = insertSeller("qna-seller-a");
        sellerBId = insertSeller("qna-seller-b");
        productAId = insertProduct(categoryId, sellerAId, "Q&A 테스트 상품 A", "LIVE");
        productBId = insertProduct(categoryId, sellerBId, "Q&A 테스트 상품 B", "LIVE");
        draftProductId = insertProduct(categoryId, sellerAId, "Q&A 비공개 상품", "DRAFT");

        given(authApiClient.createNotification(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(NotificationResult.CREATED);
    }

    private Long insertSeller(String tag) {
        Seller seller = new Seller();
        seller.setName("판매자 " + tag);
        seller.setBusinessRegistrationNo("123-45-" + String.format("%05d", Math.abs(tag.hashCode()) % 100000));
        seller.setRepresentativeName("대표자");
        seller.setAddress("서울시 강남구");
        seller.setPhone("010-0000-0000");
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

    @Test
    @DisplayName("Q&A 등록/조회/비밀글 마스킹/내 문의/소유자 삭제 및 답변완료 삭제 차단이 동작한다")
    void customerCrudAndSecretMasking() throws Exception {
        // 미인증 등록 -> 401
        mockMvc.perform(post("/api/products/{id}/questions", productAId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"재질 문의","content":"면 100% 인가요?","secret":false}
                                """))
                .andExpect(status().isUnauthorized());

        // 비공개 상품 등록 -> 404
        mockMvc.perform(post("/api/products/{id}/questions", draftProductId)
                        .header("X-User-Id", "user-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"문의","content":"내용","secret":false}
                                """))
                .andExpect(status().isNotFound());

        // 공개 문의 등록
        String encodedName = URLEncoder.encode("홍길동", StandardCharsets.UTF_8);
        MvcResult publicCreated = mockMvc.perform(post("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "user-a")
                        .header("X-User-Name", encodedName)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"배송 일정","content":"언제 출발하나요?","secret":false}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authorDisplayName").value("홍*동"))
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.mine").value(true))
                .andExpect(jsonPath("$.masked").value(false))
                .andReturn();
        String publicId = readId(publicCreated);

        // 비밀글 등록
        MvcResult secretCreated = mockMvc.perform(post("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "user-a")
                        .header("X-User-Name", encodedName)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"환불 계좌 문의","content":"개인 사정입니다","secret":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.secret").value(true))
                .andReturn();
        String secretId = readId(secretCreated);

        // 비로그인 목록: 비밀글 마스킹됨
        mockMvc.perform(get("/api/products/{id}/questions", productAId))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(jsonPath("$[0].id").value(secretId))
                .andExpect(jsonPath("$[0].title").value("비밀글입니다."))
                .andExpect(jsonPath("$[0].content").doesNotExist())
                .andExpect(jsonPath("$[0].masked").value(true))
                .andExpect(jsonPath("$[0].mine").value(false))
                .andExpect(jsonPath("$[1].id").value(publicId))
                .andExpect(jsonPath("$[1].title").value("배송 일정"))
                .andExpect(jsonPath("$[1].masked").value(false));

        // 타인 목록: 비밀글 마스킹됨
        mockMvc.perform(get("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "user-other"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("비밀글입니다."))
                .andExpect(jsonPath("$[0].masked").value(true))
                .andExpect(jsonPath("$[0].mine").value(false));

        // 작성자 목록: 비밀글 원문 노출
        mockMvc.perform(get("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "user-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("환불 계좌 문의"))
                .andExpect(jsonPath("$[0].content").value("개인 사정입니다"))
                .andExpect(jsonPath("$[0].masked").value(false))
                .andExpect(jsonPath("$[0].mine").value(true));

        // 내 문의 조회
        mockMvc.perform(get("/api/questions/me").header("X-User-Id", "user-a"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "2"))
                .andExpect(jsonPath("$[0].productName").value("Q&A 테스트 상품 A"));

        // 타인 삭제 -> 404
        mockMvc.perform(delete("/api/questions/{publicId}", publicId)
                        .header("X-User-Id", "user-other"))
                .andExpect(status().isNotFound());

        // 미존재 삭제 -> 404
        mockMvc.perform(delete("/api/questions/{publicId}", UUID.randomUUID())
                        .header("X-User-Id", "user-a"))
                .andExpect(status().isNotFound());

        // 본인 OPEN 문의 삭제 -> 204
        mockMvc.perform(delete("/api/questions/{publicId}", publicId)
                        .header("X-User-Id", "user-a"))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("관리자 RBAC·답변(감사 로그+알림)·답변 후 삭제 차단(409) 및 관리자 삭제가 동작한다")
    void adminRbacAnswerAndDelete() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "user-q")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"비밀 질문","content":"상세 내용","secret":true}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String publicId = readId(created);

        // 무인증 / ORDER_MANAGER -> 403
        mockMvc.perform(get("/api/admin/questions"))
                .andExpect(status().isForbidden());
        given(adminJwtVerifier.verify("om-tok"))
                .willReturn(new AdminPrincipal("om-sub", "om@posselect.com", Set.of("ORDER_MANAGER")));
        mockMvc.perform(get("/api/admin/questions").header("Authorization", "Bearer om-tok"))
                .andExpect(status().isForbidden());

        // PRODUCT_MANAGER -> 200 (비밀글 원문 노출)
        given(adminJwtVerifier.verify("pm-tok"))
                .willReturn(new AdminPrincipal("pm-sub", "pm@posselect.com", Set.of("PRODUCT_MANAGER")));
        mockMvc.perform(get("/api/admin/questions")
                        .param("status", "OPEN")
                        .param("productId", String.valueOf(productAId))
                        .header("Authorization", "Bearer pm-tok"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(publicId))
                .andExpect(jsonPath("$[0].title").value("비밀 질문"))
                .andExpect(jsonPath("$[0].content").value("상세 내용"));

        // 관리자 답변
        mockMvc.perform(put("/api/admin/questions/{publicId}/answer", publicId)
                        .header("Authorization", "Bearer pm-tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"answerContent":"내일 출고됩니다."}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ANSWERED"))
                .andExpect(jsonPath("$.answeredByRole").value("ADMIN"))
                .andExpect(jsonPath("$.answerContent").value("내일 출고됩니다."));

        // 알림 호출 검증
        verify(authApiClient).createNotification(
                eq("user-q"),
                eq("PRODUCT_QUESTION_ANSWERED"),
                eq("상품 Q&A 답변이 등록되었습니다"),
                contains("비밀 질문"),
                eq("https://product.posselect.com/products/" + productAId + "#qna"),
                eq("question-answered:" + publicId));

        // 감사 로그 검증
        Integer answerAuditCount = jdbc.queryForObject(
                "SELECT count(*) FROM admin_audit_logs WHERE action = 'QUESTION_ANSWER' AND target_id = ?",
                Integer.class, publicId);
        assertThat(answerAuditCount).isEqualTo(1);

        // 비로그인/타인 조회 시 비밀글 답변도 마스킹됨
        mockMvc.perform(get("/api/products/{id}/questions", productAId))
                .andExpect(jsonPath("$[0].masked").value(true))
                .andExpect(jsonPath("$[0].answerContent").doesNotExist())
                .andExpect(jsonPath("$[0].status").value("ANSWERED"));

        // 작성자 조회 시 비밀글 답변 노출
        mockMvc.perform(get("/api/products/{id}/questions", productAId).header("X-User-Id", "user-q"))
                .andExpect(jsonPath("$[0].masked").value(false))
                .andExpect(jsonPath("$[0].answerContent").value("내일 출고됩니다."));

        // 답변 완료 후 작성자 삭제 -> 409
        mockMvc.perform(delete("/api/questions/{publicId}", publicId).header("X-User-Id", "user-q"))
                .andExpect(status().isConflict());

        // 관리자 삭제 -> 204 + 감사 로그
        mockMvc.perform(delete("/api/admin/questions/{publicId}", publicId)
                        .header("Authorization", "Bearer pm-tok"))
                .andExpect(status().isNoContent());

        Integer deleteAuditCount = jdbc.queryForObject(
                "SELECT count(*) FROM admin_audit_logs WHERE action = 'QUESTION_DELETE' AND target_id = ?",
                Integer.class, publicId);
        assertThat(deleteAuditCount).isEqualTo(1);
    }

    @Test
    @DisplayName("파트너 Q&A는 본인 판매 상품만 조회/답변 가능하고 타 판매자 문의는 404를 반환한다")
    void partnerScopingAndCrossSellerDenied() throws Exception {
        MvcResult qA = mockMvc.perform(post("/api/products/{id}/questions", productAId)
                        .header("X-User-Id", "cust-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"상품A 질문","content":"A 내용","secret":true}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String qAId = readId(qA);

        MvcResult qB = mockMvc.perform(post("/api/products/{id}/questions", productBId)
                        .header("X-User-Id", "cust-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"상품B 질문","content":"B 내용","secret":false}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String qBId = readId(qB);

        given(partnerJwtVerifier.verify("seller-a-tok"))
                .willReturn(new PartnerPrincipal("pa-sub", "pa@seller.com", sellerAId));

        // 판매자 A 목록에는 상품 A 문의만 포함됨 (비밀글도 원문 노출)
        mockMvc.perform(get("/api/partner/questions").header("Authorization", "Bearer seller-a-tok"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "1"))
                .andExpect(jsonPath("$[0].id").value(qAId))
                .andExpect(jsonPath("$[0].title").value("상품A 질문"))
                .andExpect(jsonPath("$[0].content").value("A 내용"));

        // 타 판매자(B) 문의 답변 시도 -> 404 + 알림 미호출
        mockMvc.perform(put("/api/partner/questions/{publicId}/answer", qBId)
                        .header("Authorization", "Bearer seller-a-tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"answerContent":"타 판매자 답변"}
                                """))
                .andExpect(status().isNotFound());
        verifyNoInteractions(authApiClient);

        // 본인 상품(A) 문의 답변 -> 200 + SELLER + 감사 로그 + 알림
        mockMvc.perform(put("/api/partner/questions/{publicId}/answer", qAId)
                        .header("Authorization", "Bearer seller-a-tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"answerContent":"판매자 답변입니다."}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ANSWERED"))
                .andExpect(jsonPath("$.answeredByRole").value("SELLER"));

        verify(authApiClient).createNotification(
                eq("cust-1"),
                eq("PRODUCT_QUESTION_ANSWERED"),
                eq("상품 Q&A 답변이 등록되었습니다"),
                contains("상품A 질문"),
                eq("https://product.posselect.com/products/" + productAId + "#qna"),
                eq("question-answered:" + qAId));

        Integer partnerAuditCount = jdbc.queryForObject(
                "SELECT count(*) FROM admin_audit_logs WHERE action = 'PARTNER_QUESTION_ANSWER' AND target_id = ?",
                Integer.class, qAId);
        assertThat(partnerAuditCount).isEqualTo(1);
    }

    private String readId(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return node.get("id").asText();
    }
}
