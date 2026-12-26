package com.dh.product.controller;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.PartnerAuthInterceptor;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.dto.ReviewDtos.PartnerReviewResponse;
import com.dh.product.dto.ReviewDtos.ReviewReplyRequest;
import com.dh.product.service.review.ReviewService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 파트너(판매자) 전용 상품 리뷰 조회·공식 답글 API (gateway#465).
 *
 * <p>{@link PartnerAuthInterceptor} 가 partner realm 토큰과 {@code seller_id} 를 검증하며,
 * 타 판매자 상품 리뷰 접근 시 존재 여부를 노출하지 않도록 404 를 반환한다.
 */
@RestController
@RequestMapping("/api/partner/reviews")
public class PartnerReviewController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ReviewService reviewService;

    public PartnerReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping
    public ResponseEntity<List<PartnerReviewResponse>> list(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Boolean replied,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        Page<PartnerReviewResponse> result = reviewService.listPartnerReviews(
                partner.sellerId(), productId, replied, PageRequest.of(safePage, safeSize));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @PutMapping("/{reviewId}/reply")
    public ResponseEntity<PartnerReviewResponse> upsertReply(
            @PathVariable Long reviewId,
            @RequestBody(required = false) ReviewReplyRequest body,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        String content = body != null ? body.content() : null;
        return ResponseEntity.ok(reviewService.upsertPartnerReply(reviewId, content, partner));
    }

    @DeleteMapping("/{reviewId}/reply")
    public ResponseEntity<Void> deleteReply(
            @PathVariable Long reviewId,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        reviewService.deletePartnerReply(reviewId, partner);
        return ResponseEntity.noContent().build();
    }

    private static PartnerPrincipal partner(HttpServletRequest request) {
        return (PartnerPrincipal) request.getAttribute(PartnerAuthInterceptor.PRINCIPAL_ATTRIBUTE);
    }
}
