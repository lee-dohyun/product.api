package com.dh.product.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.dh.product.domain.ProductReview;

/** 상품 리뷰 API 요청·응답 DTO (gateway#333). */
public final class ReviewDtos {

    private ReviewDtos() {
    }

    public record CreateReviewRequest(
            Long orderItemId,
            Integer rating,
            String content,
            String authorDisplayName) {
    }

    public record ReportReviewRequest(String reason) {
    }

    public record UpdateReviewVisibilityRequest(
            String status,
            String reason) {
    }

    public record ReviewResponse(
            Long id,
            Long productId,
            Long orderId,
            Long orderItemId,
            String authorDisplayName,
            int rating,
            String content,
            String status,
            int reportCount,
            Instant createdAt,
            Instant updatedAt) {

        public static ReviewResponse from(ProductReview r) {
            return new ReviewResponse(
                    r.getId(),
                    r.getProductId(),
                    r.getOrderId(),
                    r.getOrderItemId(),
                    r.getAuthorDisplayName(),
                    r.getRating(),
                    r.getContent(),
                    r.getStatus().name(),
                    r.getReportCount(),
                    r.getCreatedAt(),
                    r.getUpdatedAt());
        }
    }

    /**
     * 상품별 리뷰 목록과 평점 요약·별점 분포(1~5 키, 없으면 0)를 돌려준다(gateway#333, product.api#177).
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    public record ProductReviewPageResponse(
            Long productId,
            BigDecimal ratingAvg,
            int reviewCount,
            long totalElements,
            int page,
            int size,
            List<ReviewResponse> items,
            Map<Integer, Long> ratingCounts) {

        public ProductReviewPageResponse(
                Long productId,
                BigDecimal ratingAvg,
                int reviewCount,
                long totalElements,
                int page,
                int size,
                List<ReviewResponse> items) {
            this(productId, ratingAvg, reviewCount, totalElements, page, size, items, Map.of());
        }
    }

    public record EligibleReviewItemResponse(
            Long orderId,
            Long orderItemId,
            Long productId,
            Long variantId,
            LocalDateTime deliveredAt,
            LocalDateTime createdAt) {
    }

    public record ReportReviewResponse(
            Long reviewId,
            int reportCount,
            boolean alreadyReported) {
    }

    public record AdminReviewResponse(
            Long id,
            Long productId,
            Long orderId,
            Long orderItemId,
            String userId,
            String authorDisplayName,
            int rating,
            String content,
            String status,
            int reportCount,
            String hiddenReason,
            Instant createdAt,
            Instant updatedAt) {

        public static AdminReviewResponse from(ProductReview r) {
            return new AdminReviewResponse(
                    r.getId(),
                    r.getProductId(),
                    r.getOrderId(),
                    r.getOrderItemId(),
                    r.getUserId(),
                    r.getAuthorDisplayName(),
                    r.getRating(),
                    r.getContent(),
                    r.getStatus().name(),
                    r.getReportCount(),
                    r.getHiddenReason(),
                    r.getCreatedAt(),
                    r.getUpdatedAt());
        }
    }
}
