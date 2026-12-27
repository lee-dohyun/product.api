package com.dh.product.dto;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public class ProductDtos {

    public record CategoryResponse(Long id, String name, Long parentId, Short sortOrder) {
    }

    public record ProductImageResponse(Long id, String imageUrl, Short sortOrder) {
    }

    public record VariantOptionValueResponse(Long optionId, String optionName, Long valueId, String value) {
    }

    public record VariantResponse(
            Long id,
            String sku,
            BigDecimal price,
            boolean active,
            Integer stockQuantity,
            List<VariantOptionValueResponse> optionValues) implements Serializable {
    }

    public record OptionValueResponse(Long id, String value) {
    }

    public record OptionResponse(Long id, String name, List<OptionValueResponse> values) {
    }

    // 단일 상품 조회 응답 - Redis에 JSON으로 캐싱되므로 Serializable
    // price/stockQuantity는 저장된 값이 아니라 활성 variant로부터 매번 계산된다
    // (price=최저가, stockQuantity=합계) - 목록/카드 UI가 대표값 하나를 그대로 쓸 수 있도록.
    //
    // listPrice 이하 6개는 product.api#28(노출 속성) 추가분. 할인율은 저장하지 않고
    // listPrice와 price(판매가)로 매번 파생한다 - 둘을 따로 저장하면 갈라질 수 있다.
    // ratingAvg/reviewCount는 ReviewStore.recalculateProductStats()만 갱신하는 서버 소유
    // VISIBLE 리뷰 집계값이다(product.api#176, #177). 요청 본문으로 보내도 서버가 무시한다.
    public record ProductResponse(
            Long id,
            CategoryResponse category,
            String name,
            String description,
            BigDecimal price,
            Integer stockQuantity,
            List<ProductImageResponse> images,
            List<OptionResponse> options,
            List<VariantResponse> variants,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            BigDecimal listPrice,
            BigDecimal ratingAvg,
            Integer reviewCount,
            String shippingBadge,
            boolean freeShipping,
            String brand,
            Long sellerId,
            String sellerName,
            String status,
            boolean isDemo) implements Serializable {
    }

    /**
     * 관리자 상품 목록 한 줄(admin.front#50). 공개 {@link ProductSummaryResponse} 에 필드를 더하지 않고
     * 따로 둔다 - 그 record 는 메인 페이지 Redis 캐시(MAIN_*)에 직렬화돼 들어가서, 필드를 바꾸면 배포 직후
     * 기존 캐시 엔트리 역직렬화가 깨진다. 이 DTO 는 캐시하지 않는다.
     */
    public record ProductManagementSummary(
            Long id,
            Long categoryId,
            String name,
            BigDecimal price,
            Integer stockQuantity,
            String thumbnailUrl,
            String status,
            Long sellerId,
            String sellerName,
            int totalStock,
            int lowStockVariantCount,
            int outOfStockVariantCount) {

        public ProductManagementSummary(
                Long id,
                Long categoryId,
                String name,
                BigDecimal price,
                Integer stockQuantity,
                String thumbnailUrl,
                String status,
                Long sellerId,
                String sellerName) {
            this(id, categoryId, name, price, stockQuantity, thumbnailUrl, status, sellerId, sellerName,
                    stockQuantity != null ? stockQuantity : 0, 0, 0);
        }
    }

    public record ProductSummaryResponse(
            Long id,
            Long categoryId,
            String name,
            BigDecimal price,
            Integer stockQuantity,
            String thumbnailUrl,
            BigDecimal listPrice,
            BigDecimal ratingAvg,
            Integer reviewCount,
            String shippingBadge,
            boolean freeShipping,
            String brand) {
    }

    public record ProductCreateRequest(
            @NotNull Long categoryId,
            @NotBlank String name,
            String description,
            @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal price,
            @NotNull @Min(0) Integer stockQuantity,
            List<String> imageUrls,
            @DecimalMin(value = "0", inclusive = true) BigDecimal listPrice,
            @DecimalMin(value = "0", inclusive = true) BigDecimal ratingAvg,
            @Min(0) Integer reviewCount,
            String shippingBadge,
            boolean freeShipping,
            String brand,
            // 둘 다 생략 가능 - null이면 서비스가 sellerId=1(자사)/status=LIVE로 채운다(product.api#29).
            Long sellerId,
            String status) {
    }

    public record ProductUpdateRequest(
            @NotNull Long categoryId,
            @NotBlank String name,
            String description,
            @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal price,
            @NotNull @Min(0) Integer stockQuantity,
            List<String> imageUrls,
            @DecimalMin(value = "0", inclusive = true) BigDecimal listPrice,
            @DecimalMin(value = "0", inclusive = true) BigDecimal ratingAvg,
            @Min(0) Integer reviewCount,
            String shippingBadge,
            boolean freeShipping,
            String brand,
            // 둘 다 생략 가능(null) - 그러면 기존 값을 유지한다.
            Long sellerId,
            String status) {
    }

    public record CategoryCreateRequest(@NotBlank String name, Long parentId) {
    }

    /**
     * 카테고리 수정 요청. 세 필드 모두 "보낸 것만 바꾼다"가 아니라 전체 교체다 -
     * 부분 수정(PATCH)으로 만들면 parentId 를 null 로 보내는 것이 "최상위로 올려라"인지
     * "건드리지 마라"인지 구분할 수 없다. PUT 으로 두고 화면이 항상 현재값을 채워 보낸다.
     */
    public record CategoryUpdateRequest(@NotBlank String name, Long parentId, Short sortOrder) {
    }

    public record CreateOptionRequest(@NotBlank String name) {
    }

    public record CreateOptionValueRequest(@NotBlank String value) {
    }

    public record CreateVariantRequest(
            String sku,
            @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal price,
            @NotNull @Min(0) Integer stockQuantity,
            List<Long> optionValueIds) {
    }

    public record UpdateVariantRequest(
            String sku,
            @NotNull @DecimalMin(value = "0", inclusive = true) BigDecimal price,
            @NotNull @Min(0) Integer stockQuantity,
            boolean active) {
    }

    /**
     * 주문 생성 시 order.api가 가격을 확정하기 위해 조회하는 응답. productId/productName까지
     * 함께 돌려주는 이유는, 클라이언트가 보낸 productId-variantId 조합을 믿지 않고 variantId
     * 하나만으로 나머지를 전부 서버가 결정하기 위함이다(posselect #232).
     */
    /**
     * 주문 가격 확정 응답(/internal/variants/resolve, order.api 전용). active=false 면 order.api 가 주문을
     * 거부한다 — 판매 기간 밖도 여기서 false(product.api#97). maxPurchaseQuantity 는 order.api 가 상품별
     * 합계 수량을 검사하는 데 쓴다(null = 제한 없음). 필드 추가는 order.api(Spring 기본 ObjectMapper,
     * 모르는 필드 무시)에 하위 호환이다.
     */
    public record VariantResolveResponse(
            Long variantId,
            Long productId,
            String productName,
            BigDecimal price,
            boolean active,
            Integer maxPurchaseQuantity) {
    }
}
