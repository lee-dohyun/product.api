package com.dh.product.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;
import com.dh.product.controller.ProductController;
import com.dh.product.controller.SellerController;
import com.dh.product.controller.SubmissionController;
import com.dh.product.domain.ProductStatus;
import com.dh.product.dto.ProductDtos.ProductCreateRequest;
import com.dh.product.dto.SellerDtos.SellerCreateRequest;
import com.dh.product.dto.SellerDtos.SellerResponse;
import com.dh.product.dto.SellerDtos.SellerTransitionRequest;
import com.dh.product.dto.SubmissionDtos.ReviewRequest;
import com.dh.product.dto.SubmissionDtos.SubmitRequest;
import com.dh.product.repository.CategoryRepository;

/**
 * 관리자 행위 감사 기록(gateway#330) product.api 실 DB 통합 검증.
 *
 * <p>판매자 등록·상세 조회·상태 전이 및 상품 검수 제출·승인이 {@code admin_audit_logs} 에
 * 행위자 sub·역할·행위·대상·요약으로 저장되고, 사업자등록번호·연락처·이메일 등 민감정보가
 * summary 에 들어가지 않는지 실제 Postgres(pgvector)로 검증한다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class AdminAuditLogIntegrationTest {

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
    private ProductController productController;
    @Autowired
    private SellerController sellerController;
    @Autowired
    private SubmissionController submissionController;
    @Autowired
    private CategoryRepository categoryRepository;
    @Autowired
    private AdminAuditLogRepository auditRepository;
    @Autowired
    private JdbcTemplate jdbc;

    private static MockHttpServletRequest adminRequest(String sub, String... roles) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE,
                new AdminPrincipal(sub, "staff@posselect.com", Set.of(roles)));
        return req;
    }

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM admin_audit_logs");
    }

    @Test
    @DisplayName("판매자 등록·조회·상태 전이가 감사 테이블에 남고 사업자번호·연락처·이메일은 제외된다")
    void sellerMutationsAndReadWritePiiFreeAuditRows() {
        MockHttpServletRequest req = adminRequest("staff-partner-1", "PARTNER");

        SellerResponse created = sellerController.create(new SellerCreateRequest(
                "테스트공급사", "123-45-67890", "2026-서울강남-0001",
                "김대표", "서울시 강남구 역삼로 1", "010-1111-2222", "boss@supplier.test"), req).getBody();
        assertThat(created).isNotNull();

        sellerController.get(created.id(), req);
        sellerController.transition(created.id(), new SellerTransitionRequest("SUBMITTED", "DOC_READY", "서류 완료"), req);

        List<AdminAuditLog> rows = auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(
                "SELLER", String.valueOf(created.id()));
        assertThat(rows).extracting(AdminAuditLog::getAction)
                .containsExactlyInAnyOrder("SELLER_CREATE", "SELLER_DETAIL_VIEW", "SELLER_STATUS_TRANSITION");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getActorSub()).isEqualTo("staff-partner-1");
            assertThat(row.getActorRoles()).isEqualTo("PARTNER");
            assertThat(row.getSummary()).doesNotContain("123-45-67890", "김대표", "010-1111-2222", "boss@supplier.test");
        });
    }

    @Test
    @DisplayName("상품 등록·검수 제출·승인 시 admin_audit_logs 에 기록된다")
    void submissionSubmitAndApproveWriteAuditRows() {
        MockHttpServletRequest req = adminRequest("staff-pm-1", "PRODUCT_MANAGER");
        var category = categoryRepository.findAll().stream()
                .filter(c -> c.getId() != 9108L)
                .findFirst()
                .orElseThrow();
        var created = productController.create(new ProductCreateRequest(
                category.getId(), "감사 테스트 상품", "충분히 긴 상품 설명입니다. 품질 보증.",
                new BigDecimal("19900"), 10,
                List.of("https://image.posselect.com/cdn/products/test.png"),
                null, null, null, null, false, "테스트브랜드",
                1L, ProductStatus.DRAFT.name()), req).getBody();
        assertThat(created).isNotNull();

        var submitted = submissionController.submit(new SubmitRequest(created.id()), req).getBody();
        assertThat(submitted).isNotNull();

        // 규칙 검증이 통과하지 못해 FIX_REQUESTED 라도, 상태를 IN_REVIEW 로 맞춰 승인 경로를 검증한다.
        jdbc.update("UPDATE product_submissions SET status = 'IN_REVIEW' WHERE id = ?", submitted.submissionId());
        submissionController.approve(submitted.submissionId(), new ReviewRequest("승인 완료"), req);

        List<AdminAuditLog> productRows = auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(
                "PRODUCT", String.valueOf(created.id()));
        assertThat(productRows).extracting(AdminAuditLog::getAction).contains("PRODUCT_CREATE");

        List<AdminAuditLog> rows = auditRepository.findByTargetTypeAndTargetIdOrderByCreatedAtDesc(
                "SUBMISSION", String.valueOf(submitted.submissionId()));
        assertThat(rows).extracting(AdminAuditLog::getAction)
                .containsExactlyInAnyOrder("SUBMISSION_SUBMIT", "SUBMISSION_APPROVE");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getActorSub()).isEqualTo("staff-pm-1");
            assertThat(row.getActorRoles()).isEqualTo("PRODUCT_MANAGER");
        });
    }
}
