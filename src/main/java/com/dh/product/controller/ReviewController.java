package com.dh.product.controller;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.HiddenProductAccess;
import com.dh.product.dto.ReviewDtos.CreateReviewRequest;
import com.dh.product.dto.ReviewDtos.EligibleReviewItemResponse;
import com.dh.product.dto.ReviewDtos.HelpfulVoteResponse;
import com.dh.product.dto.ReviewDtos.ProductReviewPageResponse;
import com.dh.product.dto.ReviewDtos.ReportReviewRequest;
import com.dh.product.dto.ReviewDtos.ReportReviewResponse;
import com.dh.product.dto.ReviewDtos.ReviewResponse;
import com.dh.product.dto.ReviewDtos.UpdateReviewRequest;
import com.dh.product.service.review.ReviewService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 고객용 상품 리뷰 공개/인증 API (gateway#333).
 *
 * <p>고객 신원은 게이트웨이가 주입한 {@code X-User-Id}(Keycloak sub)만 신뢰한다.
 */
@RestController
public class ReviewController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ReviewService reviewService;
    private final HiddenProductAccess hiddenProductAccess;

    public ReviewController(ReviewService reviewService, HiddenProductAccess hiddenProductAccess) {
        this.reviewService = reviewService;
        this.hiddenProductAccess = hiddenProductAccess;
    }

    /**
     * 공개: 상품별 VISIBLE 리뷰 목록 및 평점 요약·분포(product.api#177).
     * 비공개(DRAFT/PAUSED/ARCHIVED) 상품은 비직원에게 404 를 반환해 존재 여부를 숨긴다.
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @GetMapping("/api/products/{productId}/reviews")
    public ResponseEntity<ProductReviewPageResponse> listProductReviews(
            @PathVariable Long productId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer rating,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            HttpServletRequest request) {
        hiddenProductAccess.requireVisible(productId, request);
        ProductReviewPageResponse body = reviewService.getProductReviews(
                productId, pageRequest(page, size), sort, rating, userId);
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(body.totalElements()))
                .body(body);
    }

    /** 인증 고객: 해당 상품에 대해 아직 리뷰를 쓰지 않은 배송 완료 주문 항목 목록. */
    @GetMapping("/api/products/{productId}/reviews/eligible")
    public ResponseEntity<List<EligibleReviewItemResponse>> listEligibleItems(
            @PathVariable Long productId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(reviewService.getEligibleOrderItems(userId, productId));
    }

    /** 인증 고객: 구매 확정 주문 항목에 대한 리뷰 작성 (주문 항목당 1건). */
    @PostMapping("/api/products/{productId}/reviews")
    public ResponseEntity<ReviewResponse> createReview(
            @PathVariable Long productId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Name", required = false) String userName,
            @RequestBody(required = false) CreateReviewRequest request) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ReviewResponse created = reviewService.createReview(
                productId, userId, decodeUserName(userName), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /** 인증 고객: 내가 작성한 리뷰 목록. */
    @GetMapping("/api/reviews/me")
    public ResponseEntity<List<ReviewResponse>> listMyReviews(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Page<ReviewResponse> result = reviewService.getMyReviews(userId, pageRequest(page, size));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    /** 인증 고객: 본인 리뷰 수정 (타인 소유 시 404, 숨김 리뷰 409, gateway#465). */
    @PutMapping("/api/reviews/{reviewId}")
    public ResponseEntity<ReviewResponse> updateMyReview(
            @PathVariable Long reviewId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestBody(required = false) UpdateReviewRequest request) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(reviewService.updateMyReview(reviewId, userId, request));
    }

    /** 인증 고객: 리뷰 도움이 돼요 투표(멱등, 본인 리뷰 409, gateway#465). */
    @PostMapping("/api/reviews/{reviewId}/helpful")
    public ResponseEntity<HelpfulVoteResponse> voteHelpful(
            @PathVariable Long reviewId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(reviewService.voteHelpful(reviewId, userId));
    }

    /** 인증 고객: 리뷰 도움이 돼요 취소(멱등, gateway#465). */
    @DeleteMapping("/api/reviews/{reviewId}/helpful")
    public ResponseEntity<HelpfulVoteResponse> unvoteHelpful(
            @PathVariable Long reviewId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(reviewService.unvoteHelpful(reviewId, userId));
    }

    /** 인증 고객: 본인 리뷰 삭제 (타인 소유 시 404). */
    @DeleteMapping("/api/reviews/{reviewId}")
    public ResponseEntity<Void> deleteMyReview(
            @PathVariable Long reviewId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        reviewService.deleteMyReview(reviewId, userId);
        return ResponseEntity.noContent().build();
    }

    /** 인증 고객: 리뷰 신고 (동일 사용자 중복 신고 멱등 처리). */
    @PostMapping("/api/reviews/{reviewId}/report")
    public ResponseEntity<ReportReviewResponse> reportReview(
            @PathVariable Long reviewId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestBody(required = false) ReportReviewRequest request) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String reason = request != null ? request.reason() : null;
        return ResponseEntity.ok(reviewService.reportReview(reviewId, userId, reason));
    }

    /**
     * 게이트웨이는 {@code X-User-Name} 을 URL 인코딩해 넘긴다(헤더는 ISO-8859-1 만 안전, product.api#161).
     * 인코딩 형식이 아닌 값은 작성을 막지 않고 받은 그대로 쓴다.
     */
    private static String decodeUserName(String headerValue) {
        if (headerValue == null) {
            return null;
        }
        try {
            return URLDecoder.decode(headerValue, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return headerValue;
        }
    }

    private static PageRequest pageRequest(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        return PageRequest.of(safePage, safeSize);
    }
}
