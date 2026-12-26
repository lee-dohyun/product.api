package com.dh.product.service;

import java.util.Arrays;
import java.util.Optional;

/**
 * 공개 상품 목록의 정렬 기준(gateway#413, product.api#177). 값이 같은 상품끼리는 항상 최신 등록 순이다.
 *
 * @author lee-dohyun
 * @since 2026-12-25
 * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
 */
public enum ProductSort {
    LATEST("latest"),
    PRICE_ASC("price_asc"),
    PRICE_DESC("price_desc"),
    RATING_DESC("rating_desc"),
    REVIEW_COUNT_DESC("review_count_desc"),
    DISCOUNT_DESC("discount_desc");

    private final String param;

    ProductSort(String param) {
        this.param = param;
    }

    /** 요청 파라미터 값으로 찾는다. 모르는 값이면 비어 있다. */
    public static Optional<ProductSort> fromParam(String value) {
        return Arrays.stream(values()).filter(s -> s.param.equals(value)).findFirst();
    }
}
