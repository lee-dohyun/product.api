package com.dh.product.service;

/**
 * 공개 상품 목록의 조회 조건(gateway#413). null 은 "조건 없음"이다.
 *
 * @param q        상품명 또는 브랜드에 들어 있는 글자
 * @param minPrice 화면에 보이는 대표가의 하한(포함, 원)
 * @param maxPrice 화면에 보이는 대표가의 상한(포함, 원)
 * @param inStock  true 면 재고가 있는 활성 SKU 가 하나라도 있는 상품만
 */
public record ProductListCondition(
        Long categoryId, String q, Long minPrice, Long maxPrice, boolean inStock, ProductSort sort) {

    /** 카테고리·검색어만으로 최신순 조회. */
    public static ProductListCondition of(Long categoryId, String q) {
        return new ProductListCondition(categoryId, q, null, null, false, ProductSort.LATEST);
    }
}
