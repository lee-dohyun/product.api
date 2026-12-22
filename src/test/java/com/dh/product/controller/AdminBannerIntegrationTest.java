package com.dh.product.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.dh.product.config.AdminJwtVerifier;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;

/**
 * 배너 관리 API 종단 검증 (gateway#415) - 인터셉터·실 Postgres·<b>실 Redis</b>를 모두 태운다.
 *
 * <p>다른 통합 테스트는 캐시를 {@code ConcurrentMapCacheManager} 로 바꾸지만, 여기서는 "저장 직후 메인에
 * 보인다"가 완료 판정이라 운영과 같은 RedisCacheManager 로 확인한다.
 */
@SpringBootTest
@Testcontainers
class AdminBannerIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withStartupTimeout(Duration.ofMinutes(3));

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static final String ADMIN = "/api/admin/banners";
    private static final String PUBLIC = "/api/products/main/banners";

    @MockitoBean private AdminJwtVerifier verifier;
    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CacheManager cacheManager;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        jdbc.update("DELETE FROM banners WHERE idempotency_key IS NOT NULL");
        jdbc.update("DELETE FROM admin_audit_logs");
        cacheManager.getCache(CacheNames.MAIN_BANNERS).invalidate();
        for (String role : List.of("PRODUCT_MANAGER", "ORDER_MANAGER", "MEMBER_MANAGER", "SYSTEM_ADMIN")) {
            when(verifier.verify(role)).thenReturn(new AdminPrincipal("sub-" + role, role + "@x", Set.of(role)));
        }
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String role) throws Exception {
        if (role != null) {
            request.header("Authorization", "Bearer " + role);
        }
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON));
    }

    private static String body(String title, boolean active, Instant startsAt, Instant endsAt) {
        return """
                {"title":"%s","link":"/","bgColor":"var(--color-accent)","sortOrder":1,"active":%s,
                 "startsAt":%s,"endsAt":%s}""".formatted(title, active, json(startsAt), json(endsAt));
    }

    private static String json(Instant value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private ResultActions create(String key, String body) throws Exception {
        return call(post(ADMIN).header("Idempotency-Key", key).content(body), "PRODUCT_MANAGER");
    }

    private Long idOf(String key) {
        return jdbc.queryForObject("SELECT id FROM banners WHERE idempotency_key = ?", Long.class, key);
    }

    private ResultActions publicTitles(org.springframework.test.web.servlet.ResultMatcher matcher) throws Exception {
        return call(get(PUBLIC), null).andExpect(status().isOk()).andExpect(matcher);
    }

    /**
     * Spring Data Redis 의 clear() 는 삭제가 끝나기 전에 돌아온다. 한 번만 보면 대개 통과하므로 반복한다.
     */
    @Test
    @DisplayName("저장 직후 조회가 옛 배너를 읽는 일이 반복해도 없다")
    void writesAreVisibleImmediately() throws Exception {
        create("k-loop", body("loop-start", true, null, null)).andExpect(status().isCreated());
        Long id = idOf("k-loop");
        int stale = 0;
        for (int i = 0; i < 200; i++) {
            call(get(PUBLIC), null).andExpect(status().isOk());
            call(put(ADMIN + "/" + id).content(body("loop-" + i, true, null, null)), "PRODUCT_MANAGER")
                    .andExpect(status().isOk());
            String seen = call(get(PUBLIC), null).andReturn().getResponse().getContentAsString();
            stale += seen.contains("\"loop-" + i + "\"") ? 0 : 1;
        }
        assertThat(stale).isZero();
    }

    @Test
    @DisplayName("PRODUCT_MANAGER·SYSTEM_ADMIN 만 통과하고 그 외 역할과 무토큰은 조회까지 403")
    void onlyProductManagers() throws Exception {
        for (String role : new String[] { "ORDER_MANAGER", "MEMBER_MANAGER", null }) {
            call(get(ADMIN), role).andExpect(status().isForbidden());
            call(post(ADMIN).header("Idempotency-Key", "k").content(body("x", true, null, null)), role)
                    .andExpect(status().isForbidden());
            call(put(ADMIN + "/9001").content(body("x", true, null, null)), role).andExpect(status().isForbidden());
            call(delete(ADMIN + "/9001"), role).andExpect(status().isForbidden());
        }
        call(get(ADMIN), "PRODUCT_MANAGER").andExpect(status().isOk());
        call(get(ADMIN), "SYSTEM_ADMIN").andExpect(status().isOk());
    }

    @Test
    @DisplayName("생성·수정·삭제가 캐시된 메인 목록에 바로 반영되고 감사 기록이 남는다")
    void writesEvictCacheAndAudit() throws Exception {
        publicTitles(jsonPath("$[*].title", not(hasItem("새 배너")))); // 캐시를 채운다
        assertThat(cacheManager.getCache(CacheNames.MAIN_BANNERS).get(
                org.springframework.cache.interceptor.SimpleKey.EMPTY)).isNotNull();

        create("k1", body("새 배너", true, null, null)).andExpect(status().isCreated());
        Long id = idOf("k1");
        publicTitles(jsonPath("$[*].title", hasItem("새 배너")));

        call(put(ADMIN + "/" + id).content(body("고친 배너", true, null, null)), "PRODUCT_MANAGER")
                .andExpect(status().isOk());
        publicTitles(jsonPath("$[*].title", hasItem("고친 배너")));

        call(put(ADMIN + "/" + id).content(body("고친 배너", false, null, null)), "PRODUCT_MANAGER")
                .andExpect(status().isOk());
        publicTitles(jsonPath("$[*].title", not(hasItem("고친 배너"))));

        call(delete(ADMIN + "/" + id), "PRODUCT_MANAGER").andExpect(status().isNoContent());
        call(delete(ADMIN + "/" + id), "PRODUCT_MANAGER").andExpect(status().isNotFound());

        assertThat(jdbc.queryForList(
                "SELECT action FROM admin_audit_logs WHERE target_type = 'BANNER' AND target_id = ?"
                        + " AND actor_sub = 'sub-PRODUCT_MANAGER' ORDER BY id", String.class, String.valueOf(id)))
                .containsExactly("BANNER_CREATE", "BANNER_UPDATE", "BANNER_UPDATE", "BANNER_DELETE");
    }

    @Test
    @DisplayName("노출 기간 밖의 배너는 관리 목록에만 보인다")
    void periodLimitsPublicList() throws Exception {
        Instant now = Instant.now();
        create("future", body("예정", true, now.plusSeconds(3600), null)).andExpect(status().isCreated());
        create("past", body("종료", true, null, now.minusSeconds(3600))).andExpect(status().isCreated());
        create("now", body("진행", true, now.minusSeconds(3600), now.plusSeconds(3600))).andExpect(status().isCreated());

        publicTitles(jsonPath("$[*].title", hasItem("진행")))
                .andExpect(jsonPath("$[*].title", not(hasItem("예정"))))
                .andExpect(jsonPath("$[*].title", not(hasItem("종료"))));
        call(get(ADMIN), "PRODUCT_MANAGER")
                .andExpect(jsonPath("$[*].title", hasItem("예정")))
                .andExpect(jsonPath("$[*].title", hasItem("종료")));
    }

    @Test
    @DisplayName("같은 Idempotency-Key 로 동시에 여러 번 보내도 배너는 하나만 생긴다")
    void createIsIdempotent() throws Exception {
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            Callable<Integer> request = () ->
                    create("same", body("한 번만", true, null, null)).andReturn().getResponse().getStatus();
            for (Future<Integer> f : pool.invokeAll(java.util.Collections.nCopies(6, request))) {
                statuses.add(f.get());
            }
        }
        assertThat(statuses).containsOnlyOnce(201).containsOnly(200, 201);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM banners WHERE idempotency_key = 'same'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM admin_audit_logs WHERE action = 'BANNER_CREATE'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("허용되지 않은 색·키 누락은 400 이고 저장되지 않는다")
    void rejectsInvalid() throws Exception {
        create("bad", body("x", true, null, null).replace("--color-accent", "--color-primary"))
                .andExpect(status().isBadRequest());
        call(post(ADMIN).content(body("x", true, null, null)), "PRODUCT_MANAGER").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM banners WHERE idempotency_key IS NOT NULL", Integer.class))
                .isZero();
    }
}
