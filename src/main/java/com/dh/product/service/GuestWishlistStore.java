package com.dh.product.service;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * 비회원 찜 보관소. {@code wishlist:guest:{uuid}} 정렬 집합에 상품 ID 를 찜한 시각 순으로 둔다.
 *
 * <p>DB 에 두지 않는 이유는 방치된 비회원 행이 쌓이면 정리 작업이 따로 필요해서다. 운영 Redis 는
 * {@code allkeys-lru} 라 30일 전에도 지워질 수 있다 - 사라져도 되는 데이터로 다룬다.
 *
 * @author lee-dohyun
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/479">gateway#479</a>
 */
@Component
public class GuestWishlistStore {

    public static final Duration TTL = Duration.ofDays(30);
    static final int MAX_ITEMS = 100;
    private static final String KEY_PREFIX = "wishlist:guest:";

    // 개수 확인과 추가를 한 번에 해야 동시 요청이 상한을 넘기지 않는다. 0 = 상한 초과.
    private static final RedisScript<Long> ADD = new DefaultRedisScript<>("""
            if not redis.call('ZSCORE', KEYS[1], ARGV[1]) then
              if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[3]) then return 0 end
              redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
            end
            redis.call('EXPIRE', KEYS[1], ARGV[4])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;

    public GuestWishlistStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 쿠키 값은 고칠 수 있으므로 우리가 발급한 형식(UUID)만 받는다. */
    public static boolean isGuestId(String id) {
        if (id == null || id.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 이미 찜한 상품이면 그대로 둔다(멱등). */
    public void add(String guestId, Long productId) {
        Long added = redis.execute(ADD, List.of(key(guestId)), productId.toString(),
                String.valueOf(System.currentTimeMillis()), String.valueOf(MAX_ITEMS),
                String.valueOf(TTL.toSeconds()));
        if (added == null || added == 0) {
            throw new GuestWishlistLimitException(MAX_ITEMS);
        }
    }

    public void remove(String guestId, Long productId) {
        redis.opsForZSet().remove(key(guestId), productId.toString());
        redis.expire(key(guestId), TTL);
    }

    /** 최근에 찜한 것부터. */
    public List<Long> productIds(String guestId) {
        Set<String> ids = redis.opsForZSet().reverseRange(key(guestId), 0, -1);
        return ids == null ? List.of() : ids.stream().map(Long::valueOf).toList();
    }

    /** 상품 ID → 찜한 시각(epoch millis). */
    Map<Long, Long> entries(String guestId) {
        Set<TypedTuple<String>> tuples = redis.opsForZSet().rangeWithScores(key(guestId), 0, -1);
        Map<Long, Long> entries = new LinkedHashMap<>();
        if (tuples != null) {
            tuples.forEach(t -> entries.put(Long.valueOf(t.getValue()), t.getScore().longValue()));
        }
        return entries;
    }

    /** 옮긴 것만 지운다 - 읽은 뒤에 다른 탭이 추가한 찜을 함께 지우지 않기 위해 키째 지우지 않는다. */
    void removeAll(String guestId, Collection<Long> productIds) {
        redis.opsForZSet().remove(key(guestId), productIds.stream().map(String::valueOf).toArray());
    }

    private static String key(String guestId) {
        return KEY_PREFIX + guestId;
    }
}
