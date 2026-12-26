package com.dh.product.service;

import java.math.BigDecimal;

/**
 * 공개 상품 목록의 조회 조건(gateway#413, product.api#177). null 은 "조건 없음"이다.
 *
 * @param q            상품명 또는 브랜드에 들어 있는 공백 구분 다중 키워드(AND)
 * @param minPrice     화면에 보이는 대표가의 하한(포함, 원)
 * @param maxPrice     화면에 보이는 대표가의 상한(포함, 원)
 * @param inStock      true 면 재고가 있는 활성 SKU 가 하나라도 있는 상품만
 * @param freeShipping 무료배송 여부 필터(null 이면 전체)
 * @param minRating    최소 평점(포함, null 이면 전체)
 * @param brand        브랜드명 대소문자 무시 정확 일치(null 이면 전체)
 * @param excludeDemo  true 면 데모 시드 상품(is_demo = true)을 뺀다(gateway#447)
 * @author lee-dohyun
 * @since 2026-12-25
 * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
 */
public record ProductListCondition(
        Long categoryId,
        String q,
        Long minPrice,
        Long maxPrice,
        boolean inStock,
        ProductSort sort,
        Boolean freeShipping,
        BigDecimal minRating,
        String brand,
        boolean excludeDemo) {

    /** 기존 6인자 시그니처 호환용 생성자. */
    public ProductListCondition(
            Long categoryId, String q, Long minPrice, Long maxPrice, boolean inStock, ProductSort sort) {
        this(categoryId, q, minPrice, maxPrice, inStock, sort, null, null, null, false);
    }

    /** 카테고리·검색어만으로 최신순 조회. */
    public static ProductListCondition of(Long categoryId, String q) {
        return new ProductListCondition(categoryId, q, null, null, false, ProductSort.LATEST, null, null, null, false);
    }
}
