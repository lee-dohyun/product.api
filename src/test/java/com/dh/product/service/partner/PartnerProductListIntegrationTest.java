package com.dh.product.service.partner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Arrays;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.CacheNames;
import com.dh.product.config.PartnerJwtVerifier;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;
import com.dh.product.domain.SellerType;
import com.dh.product.repository.SellerRepository;

/**
 * 파트너 "내 상품" 쪽 나누기·검색·상태 거르기(partner.front#53). 실제 Postgres 로 판매자 격리와 LIKE 이스케이프를 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "app.cors-allowed-origin-pattern=https://*.posselect.com"
})
class PartnerProductListIntegrationTest {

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

    @MockitoBean private PartnerJwtVerifier partnerJwtVerifier;

    private Long sellerA;
    private Long sellerB;

    @BeforeEach
    void setUp() {
        sellerA = insertSeller("list-a-" + System.nanoTime());
        sellerB = insertSeller("list-b-" + System.nanoTime());
        when(partnerJwtVerifier.verify("partner-a"))
                .thenReturn(new PartnerPrincipal("sub-a", "partner-a@example.com", sellerA));
        when(partnerJwtVerifier.verify("partner-b"))
                .thenReturn(new PartnerPrincipal("sub-b", "partner-b@example.com", sellerB));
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

    private Long insertProduct(Long sellerId, String name, String status) {
        return jdbc.queryForObject("""
                INSERT INTO products (category_id, seller_id, name, status, free_shipping, review_count, created_at, updated_at)
                VALUES ((SELECT MIN(id) FROM categories), ?, ?, ?, FALSE, 0, NOW(), NOW())
                RETURNING id
                """, Long.class, sellerId, name, status);
    }

    private void insertSubmission(Long productId, Long sellerId, String status) {
        jdbc.update("""
                INSERT INTO product_submissions (product_id, seller_id, status, submitted_by, created_at, updated_at)
                VALUES (?, ?, ?, 'partner@example.com', NOW(), NOW())
                """, productId, sellerId, status);
    }

    private ResultActions list(String token, String... params) throws Exception {
        var request = get("/api/partner/products").header("Authorization", "Bearer " + token);
        for (int i = 0; i < params.length; i += 2) {
            request.param(params[i], params[i + 1]);
        }
        return mockMvc.perform(request);
    }

    private void expect(ResultActions result, long total, Long... ids) throws Exception {
        result.andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", String.valueOf(total)))
                .andExpect(jsonPath("$[*].id").value(is(
                        Arrays.stream(ids).map(Long::intValue).toList())));
    }

    /** 배포돼 있는 partner.front 는 매개변수 없이 부르고 전체 배열을 기대한다. */
    @Test
    void noParametersStillReturnsEverything() throws Exception {
        for (int i = 0; i < 51; i++) {
            insertProduct(sellerA, "상품 " + i, "DRAFT");
        }

        list("partner-a")
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Total-Count"))
                .andExpect(jsonPath("$.length()").value(51));
    }

    @Test
    void pagesNewestFirstAndCapsSizeAtFifty() throws Exception {
        for (int i = 0; i < 51; i++) {
            insertProduct(sellerA, "상품 " + i, "DRAFT");
        }

        for (String size : List.of("50", "51", "100000")) {
            list("partner-a", "size", size)
                    .andExpect(header().string("X-Total-Count", "51"))
                    .andExpect(jsonPath("$.length()").value(50))
                    .andExpect(jsonPath("$[0].name").value("상품 50"));
        }
        list("partner-a", "page", "1")
                .andExpect(header().string("X-Total-Count", "51"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("상품 0"));
        list("partner-a", "page", "-1", "size", "0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        list("partner-a", "page", String.valueOf(Integer.MAX_VALUE))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Total-Count", "51"))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void searchesByNameOrNumber() throws Exception {
        Long cream = insertProduct(sellerA, "Hand Cream 50ml", "LIVE");
        Long shampoo = insertProduct(sellerA, "샴푸", "LIVE");

        expect(list("partner-a", "q", "  cream HAND "), 1, cream);
        expect(list("partner-a", "q", String.valueOf(shampoo)), 1, shampoo);
        expect(list("partner-a", "q", ""), 2, shampoo, cream);
        expect(list("partner-a", "q", "없는상품"), 0);
    }

    @Test
    void wildcardsInKeywordAreLiteral() throws Exception {
        Long percent = insertProduct(sellerA, "면 100% 티셔츠", "LIVE");
        Long underscore = insertProduct(sellerA, "A_B 케이블", "LIVE");
        Long backslash = insertProduct(sellerA, "C\\D 케이블", "LIVE");
        insertProduct(sellerA, "면 1000 티셔츠 AXB", "LIVE");

        expect(list("partner-a", "q", "%"), 1, percent);
        expect(list("partner-a", "q", "_"), 1, underscore);
        expect(list("partner-a", "q", "a_b"), 1, underscore);
        expect(list("partner-a", "q", "\\"), 1, backslash);
    }

    @Test
    void filtersByProductStatusAndLatestSubmission() throws Exception {
        Long neverSubmitted = insertProduct(sellerA, "미제출", "DRAFT");
        Long inReview = insertProduct(sellerA, "심사중", "DRAFT");
        insertSubmission(inReview, sellerA, "IN_REVIEW");
        // 옛 제출은 승인, 최근 제출은 보완 필요 - 최근 것으로만 걸러야 한다.
        Long needsFix = insertProduct(sellerA, "보완", "DRAFT");
        insertSubmission(needsFix, sellerA, "LIVE");
        insertSubmission(needsFix, sellerA, "NEEDS_FIX");
        Long live = insertProduct(sellerA, "판매중", "LIVE");
        insertSubmission(live, sellerA, "LIVE");

        expect(list("partner-a", "status", "DRAFT"), 3, needsFix, inReview, neverSubmitted);
        expect(list("partner-a", "submissionStatus", "NEEDS_FIX"), 1, needsFix);
        expect(list("partner-a", "submissionStatus", "LIVE"), 1, live);
        expect(list("partner-a", "submissionStatus", "NONE"), 1, neverSubmitted);
        expect(list("partner-a", "submissionStatus", "NONE,IN_REVIEW"), 2, inReview, neverSubmitted);
        expect(list("partner-a", "status", "LIVE", "submissionStatus", "NONE"), 0);
        expect(list("partner-a", "status", "DRAFT", "submissionStatus", "NEEDS_FIX,IN_REVIEW", "q", "보완"), 1, needsFix);
    }

    @ParameterizedTest
    @ValueSource(strings = {"status", "submissionStatus"})
    void unknownStatusIsBadRequest(String param) throws Exception {
        list("partner-a", param, "WRONG").andExpect(status().isBadRequest());
    }

    /** 어떤 조건으로도 남의 상품이 나오지 않는다. */
    @Test
    void neverReturnsOtherSellersProducts() throws Exception {
        Long mine = insertProduct(sellerA, "공통 이름", "DRAFT");
        Long othersDraft = insertProduct(sellerB, "공통 이름", "DRAFT");
        Long othersLive = insertProduct(sellerB, "공통 이름", "LIVE");
        insertSubmission(othersLive, sellerB, "LIVE");

        expect(list("partner-a", "page", "0"), 1, mine);
        expect(list("partner-a", "q", "공통"), 1, mine);
        expect(list("partner-a", "q", String.valueOf(othersLive)), 0);
        expect(list("partner-a", "status", "LIVE"), 0);
        expect(list("partner-a", "submissionStatus", "LIVE"), 0);
        expect(list("partner-a", "submissionStatus", "NONE"), 1, mine);
        expect(list("partner-a", "submissionStatus", "NONE,LIVE", "status", "DRAFT", "q", "공통"), 1, mine);
        // 토큰의 판매자만 본다 - 요청으로 판매자를 바꿀 수 없다.
        expect(list("partner-a", "page", "0", "sellerId", String.valueOf(sellerB)), 1, mine);
        expect(list("partner-b", "page", "0"), 2, othersLive, othersDraft);
        mockMvc.perform(get("/api/partner/products").param("page", "0")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/partner/products/counts")).andExpect(status().isUnauthorized());
    }

    @Test
    void countsOwnProductsByStatusAndLatestSubmission() throws Exception {
        insertProduct(sellerA, "미제출 1", "DRAFT");
        insertProduct(sellerA, "미제출 2", "DRAFT");
        Long resubmitted = insertProduct(sellerA, "재제출", "DRAFT");
        insertSubmission(resubmitted, sellerA, "LIVE");
        insertSubmission(resubmitted, sellerA, "NEEDS_FIX");
        insertProduct(sellerB, "남의 상품", "LIVE");

        String body = mockMvc.perform(get("/api/partner/products/counts").header("Authorization", "Bearer partner-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(body)
                .contains("{\"status\":\"DRAFT\",\"submissionStatus\":null,\"count\":2}")
                .contains("{\"status\":\"DRAFT\",\"submissionStatus\":\"NEEDS_FIX\",\"count\":1}");
    }
}
