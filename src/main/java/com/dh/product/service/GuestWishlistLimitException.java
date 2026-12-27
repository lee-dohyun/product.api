package com.dh.product.service;

/**
 * 비회원 찜이 상한에 닿았다. 이미 찜한 상품을 뜻하는 409 와 섞이면 화면이 성공으로 읽으므로 422 로 매핑한다.
 *
 * @author lee-dohyun
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/479">gateway#479</a>
 */
public class GuestWishlistLimitException extends RuntimeException {

    private final int limit;

    public GuestWishlistLimitException(int limit) {
        super("guest wishlist limit reached: " + limit);
        this.limit = limit;
    }

    public int getLimit() {
        return limit;
    }
}
