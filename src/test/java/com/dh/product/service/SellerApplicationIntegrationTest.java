package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.domain.SellerStatus;
import com.dh.product.dto.SellerDtos.SellerApplicationRequest;
import com.dh.product.dto.SellerDtos.SellerCreateRequest;
import com.dh.product.dto.SellerDtos.SellerDetailResponse;

/** 협력사 화면 가입 신청의 반영 규칙(gateway#433)을 실제 DB 로 확인한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class SellerApplicationIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @Autowired
    private SellerApplicationService applicationService;
    @Autowired
    private SellerService sellerService;
    @Autowired
    private JdbcTemplate jdbc;

    private static SellerApplicationRequest request(String name) {
        return new SellerApplicationRequest(
                name, "123-45-67890", null, "홍길동", "서울시 중구 1", "02-1234-5678", "shop@example.com");
    }

    private Long sellerId(UUID applicationId) {
        return jdbc.queryForObject("select id from sellers where signup_application_id = ?", Long.class, applicationId);
    }

    private SellerDetailResponse seller(UUID applicationId) {
        return sellerService.getSeller(sellerId(applicationId));
    }

    private void transition(UUID applicationId, SellerStatus to) {
        sellerService.transition(sellerId(applicationId), to, null, null, "tester");
    }

    @Test
    @DisplayName("신청은 심사 대기 판매자 하나가 되고, 심사 시작 전에 다시 내면 내용만 바뀐다")
    void 신청과_수정() {
        UUID id = UUID.randomUUID();
        applicationService.submit(id, request("처음"));
        applicationService.submit(id, request("고침"));

        SellerDetailResponse detail = seller(id);
        assertThat(detail.seller().status()).isEqualTo("SUBMITTED");
        assertThat(detail.seller().type()).isEqualTo("SUPPLIER");
        assertThat(detail.seller().name()).isEqualTo("고침");
        assertThat(detail.history()).singleElement()
                .satisfies(h -> assertThat(h.changedBy()).isEqualTo("partner-signup"));
    }

    @Test
    @DisplayName("심사 중이거나 승인된 판매자는 다시 신청해도 바뀌지 않는다")
    void 심사_시작_뒤에는_그대로() {
        UUID id = UUID.randomUUID();
        applicationService.submit(id, request("원래"));
        transition(id, SellerStatus.IN_REVIEW);
        applicationService.submit(id, request("바꿈"));
        assertThat(seller(id).seller().status()).isEqualTo("IN_REVIEW");
        transition(id, SellerStatus.ACTIVE);
        applicationService.submit(id, request("바꿈"));
        assertThat(seller(id).seller().status()).isEqualTo("ACTIVE");
        assertThat(seller(id).seller().name()).isEqualTo("원래");
    }

    @Test
    @DisplayName("반려된 뒤 다시 내면 고친 내용으로 심사 대기가 되고 이력이 남는다")
    void 반려_후_재신청() {
        UUID id = UUID.randomUUID();
        applicationService.submit(id, request("원래"));
        transition(id, SellerStatus.IN_REVIEW);
        transition(id, SellerStatus.REJECTED);
        applicationService.submit(id, request("보완"));

        assertThat(seller(id).seller().status()).isEqualTo("SUBMITTED");
        assertThat(seller(id).seller().name()).isEqualTo("보완");
        assertThat(seller(id).history().get(0)).satisfies(h -> {
            assertThat(h.fromStatus()).isEqualTo("REJECTED");
            assertThat(h.toStatus()).isEqualTo("SUBMITTED");
        });
    }

    @Test
    @DisplayName("신청 번호는 화면 가입 판매자에게만 있다")
    void 판매자로_찾기() {
        UUID id = UUID.randomUUID();
        applicationService.submit(id, request("상점"));
        assertThat(applicationService.findBySeller(sellerId(id))).get()
                .satisfies(s -> assertThat(s.signupApplicationId()).isEqualTo(id));

        Long byStaff = sellerService.createSeller(new SellerCreateRequest(
                "대리등록", "1", null, "a", "b", "c", "d@example.com")).id();
        assertThat(applicationService.findBySeller(byStaff)).isEmpty();
        assertThat(applicationService.findBySeller(999_999L)).isEmpty();
    }
}
