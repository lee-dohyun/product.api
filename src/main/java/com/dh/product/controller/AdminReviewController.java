package com.dh.product.controller;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.dto.ReviewDtos.AdminReviewResponse;
import com.dh.product.dto.ReviewDtos.ReviewReplyRequest;
import com.dh.product.dto.ReviewDtos.UpdateReviewVisibilityRequest;
import com.dh.product.service.review.ReviewService;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PutMapping;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 리뷰 모더레이션 API (gateway#333).
 *
 * <p>{@link AdminAuthInterceptor} 가 {@code PRODUCT_MANAGER} / {@code SYSTEM_ADMIN} 역할을 검증한다.
 */
@RestController
@RequestMapping("/api/admin/reviews")
public class AdminReviewController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ReviewService reviewService;

    public AdminReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping
    public ResponseEntity<List<AdminReviewResponse>> listReviews(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean reportedOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        Page<AdminReviewResponse> result = reviewService.listAdminReviews(
                status, reportedOnly, PageRequest.of(safePage, safeSize));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @PatchMapping("/{reviewId}/visibility")
    public ResponseEntity<AdminReviewResponse> updateVisibility(
            @PathVariable Long reviewId,
            @RequestBody(required = false) UpdateReviewVisibilityRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = (AdminPrincipal) httpRequest.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        String status = request != null ? request.status() : null;
        String reason = request != null ? request.reason() : null;
        return ResponseEntity.ok(reviewService.updateVisibility(reviewId, status, reason, admin));
    }

    @PutMapping("/{reviewId}/reply")
    public ResponseEntity<AdminReviewResponse> upsertReply(
            @PathVariable Long reviewId,
            @RequestBody(required = false) ReviewReplyRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = (AdminPrincipal) httpRequest.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        String content = request != null ? request.content() : null;
        return ResponseEntity.ok(reviewService.upsertAdminReply(reviewId, content, admin));
    }

    @DeleteMapping("/{reviewId}/reply")
    public ResponseEntity<Void> deleteReply(
            @PathVariable Long reviewId,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = (AdminPrincipal) httpRequest.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        reviewService.deleteAdminReply(reviewId, admin);
        return ResponseEntity.noContent().build();
    }
}
