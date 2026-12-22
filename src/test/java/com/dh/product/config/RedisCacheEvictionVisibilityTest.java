package com.dh.product.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 캐시를 비운 직후의 조회가 옛 값을 읽지 않는지 실제 Redis 로 확인한다 (gateway#430).
 *
 * <p>Spring Data Redis 4 의 기본 writer 는 삭제 명령을 보내기만 하고 돌아온다. 타이밍 문제라 한 번으로는
 * 드러나지 않아 반복하고, 메모리 캐시({@code ConcurrentMapCacheManager})로는 재현되지 않는다.
 */
@Testcontainers
class RedisCacheEvictionVisibilityTest {

    private static final int ROUNDS = 2000;
    private static final Integer KEY = 8;

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static Cache cache;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        RedisCacheManager manager = new RedisConfig().cacheManager(connectionFactory);
        manager.afterPropertiesSet();
        cache = manager.getCache(CacheNames.MAIN_BEST);
    }

    @AfterAll
    static void tearDown() {
        connectionFactory.destroy();
    }

    @Test
    @DisplayName("evict() 직후 조회는 옛 값을 읽지 않는다")
    void evictIsVisibleImmediately() {
        assertThat(staleReadsAfter(c -> c.evict(KEY))).isZero();
    }

    @Test
    @DisplayName("clear()(@CacheEvict(allEntries = true)) 직후 조회는 옛 값을 읽지 않는다")
    void clearIsVisibleImmediately() {
        assertThat(staleReadsAfter(Cache::clear)).isZero();
    }

    private static int staleReadsAfter(Consumer<Cache> eviction) {
        int stale = 0;
        for (int i = 0; i < ROUNDS; i++) {
            cache.put(KEY, List.of());
            eviction.accept(cache);
            if (cache.get(KEY) != null) {
                stale++;
            }
        }
        return stale;
    }
}
