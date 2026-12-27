package com.dh.product.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedRuntimeException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 비회원 찜을 계정 찜으로 옮긴다.
 *
 * <p>찜은 합집합이라 두 번 실행해도 결과가 같다. 그래서 장바구니(GETDEL)와 반대로 DB 커밋이 끝난 뒤에
 * Redis 에서 지운다 - 먼저 지우면 DB 가 실패했을 때 찜이 사라진다. 조회 요청에서도 불리므로 읽기 전용
 * 트랜잭션에 합류하지 않도록 {@link WishlistService} 와 빈을 나눴다.
 *
 * @author lee-dohyun
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/479">gateway#479</a>
 */
@Component
public class GuestWishlistMerger {

    private static final Logger log = LoggerFactory.getLogger(GuestWishlistMerger.class);

    // 삭제된 상품과 미공개 DRAFT 는 옮기지 않는다. PAUSED/ARCHIVED 는 계정 찜처럼 "구매 불가"로 남긴다.
    private static final String INSERT = """
            INSERT INTO wishlist_items (user_id, product_id, created_at)
            SELECT ?, p.id, ? FROM products p WHERE p.id = ? AND p.status <> 'DRAFT'
            ON CONFLICT (user_id, product_id) DO NOTHING
            """;

    private final GuestWishlistStore store;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public GuestWishlistMerger(GuestWishlistStore store, JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.store = store;
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /**
     * @return 비회원 쿠키를 버려도 되면 true. 실패하면 false 를 돌려주고 비회원 찜을 남겨 다음 요청에서
     *     다시 옮긴다 - 병합이 안 된다고 회원이 자기 찜까지 못 보게 하지 않는다.
     */
    public boolean merge(String guestId, String userId) {
        try {
            Map<Long, Long> moved = transaction.execute(status -> {
                // 같은 회원의 병합을 줄 세운다. 먼저 읽은 요청이 늦게 저장해 방금 해제한 찜을 되살리는 것을 막는다.
                jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> { }, "wishlist:" + userId);
                Map<Long, Long> entries = new TreeMap<>(store.entries(guestId));
                List<Object[]> rows = entries.entrySet().stream()
                        .map(e -> new Object[] {userId, toTimestamp(e.getValue()), e.getKey()})
                        .toList();
                if (!rows.isEmpty()) {
                    jdbc.batchUpdate(INSERT, rows);
                }
                return entries;
            });
            if (!moved.isEmpty()) {
                store.removeAll(guestId, moved.keySet());
            }
            return true;
        } catch (NestedRuntimeException e) {
            log.warn("비회원 찜 병합 실패 - 다음 요청에서 다시 시도한다", e);
            return false;
        }
    }

    /** {@code WishlistItem.createdAt} 과 같은 JVM 시간대의 지역 시각으로 맞춘다. */
    private static Timestamp toTimestamp(long epochMillis) {
        return Timestamp.valueOf(LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault()));
    }
}
