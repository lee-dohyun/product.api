package com.dh.product.dto;

import java.math.BigDecimal;

import com.dh.product.domain.WishlistItem;

/**
 * 찜 목록 응답 DTO (product.api#177). 가격·정가·썸네일·재고·구매 가능 여부를 배치 조회로 보강한다.
 *
 * @author lee-dohyun
 * @since 2026-12-25
 * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
 */
public record WishlistResponse(
    Long id,
    Long productId,
    String productName,
    BigDecimal price,
    BigDecimal listPrice,
    String thumbnailUrl,
    Integer stockQuantity,
    boolean available
) {
    public static WishlistResponse from(WishlistItem item) {
        var product = item.getProduct();
        return new WishlistResponse(
            item.getId(),
            product.getId(),
            product.getName(),
            null,
            product.getListPrice(),
            null,
            0,
            product.isPubliclyVisible()
        );
    }
}
