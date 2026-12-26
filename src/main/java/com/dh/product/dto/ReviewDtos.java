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

    public record UpdateReviewRequest(
            Integer rating,
            String content) {
    }

    public record ReviewReplyRequest(String content) {
    }

    public record HelpfulVoteResponse(
            Long reviewId,
            int helpfulCount,
            boolean helpfulByMe) {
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
            Instant updatedAt,
            int helpfulCount,
            boolean helpfulByMe,
            boolean mine,
            String replyContent,
            String replyAuthorType,
            Instant repliedAt,
            Instant replyUpdatedAt) {

        public ReviewResponse(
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
            this(id, productId, orderId, orderItemId, authorDisplayName, rating, content, status,
                    reportCount, createdAt, updatedAt, 0, false, false, null, null, null, null);
        }

        /** 주문 식별자({@code orderId}·{@code orderItemId})는 작성자 본인({@code mine})에게만 채운다. */
        public static ReviewResponse from(ProductReview r, boolean helpfulByMe, boolean mine) {
            return new ReviewResponse(
                    r.getId(),
                    r.getProductId(),
                    mine ? r.getOrderId() : null,
                    mine ? r.getOrderItemId() : null,
                    r.getAuthorDisplayName(),
                    r.getRating(),
                    r.getContent(),
                    r.getStatus().name(),
                    r.getReportCount(),
                    r.getCreatedAt(),
                    r.getUpdatedAt(),
                    r.getHelpfulCount(),
                    helpfulByMe,
                    mine,
                    r.getReplyContent(),
                    r.getReplyAuthorType(),
                    r.getRepliedAt(),
                    r.getReplyUpdatedAt());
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
            Instant updatedAt,
            int helpfulCount,
            String replyContent,
            String replyAuthorType,
            Instant repliedAt,
            Instant replyUpdatedAt) {

        public AdminReviewResponse(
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
            this(id, productId, orderId, orderItemId, userId, authorDisplayName, rating, content,
                    status, reportCount, hiddenReason, createdAt, updatedAt, 0, null, null, null, null);
        }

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
                    r.getUpdatedAt(),
                    r.getHelpfulCount(),
                    r.getReplyContent(),
                    r.getReplyAuthorType(),
                    r.getRepliedAt(),
                    r.getReplyUpdatedAt());
        }
    }

    /** 파트너 리뷰 목록 응답 — 개인정보(userId)를 제외하고 상품명을 포함한다(gateway#465). */
    public record PartnerReviewResponse(
            Long id,
            Long productId,
            String productName,
            String authorDisplayName,
            int rating,
            String content,
            int helpfulCount,
            String replyContent,
            String replyAuthorType,
            Instant repliedAt,
            Instant replyUpdatedAt,
            Instant createdAt) {
    }
}
