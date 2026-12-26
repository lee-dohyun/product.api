package com.dh.product.service.review;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.NoSuchElementException;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductReview;
import com.dh.product.domain.ProductReviewReport;
import com.dh.product.domain.ReviewStatus;
import com.dh.product.dto.ReviewDtos.ReportReviewResponse;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductReviewReportRepository;
import com.dh.product.repository.ProductReviewRepository;
import com.dh.product.repository.ProductReviewRepository.ReviewStatsRow;

/**
 * 상품 리뷰의 DB 쓰기·평점 집계·캐시 무효화를 담당하는 트랜잭션 경계 컴포넌트 (gateway#333).
 *
 * <p>원격 HTTP 호출({@link OrderReviewClient})은 절대 이 클래스 안에 두지 않는다.
 * 모든 평점 재계산은 상품 행을 {@code FOR UPDATE} 로 잠근 뒤 {@code VISIBLE} 리뷰만으로
 * 원자적으로 갱신하고 상품·메인 캐시를 즉시 비운다.
 */
@Component
public class ReviewStore {

    private final ProductRepository productRepository;
    private final ProductReviewRepository reviewRepository;
    private final ProductReviewReportRepository reportRepository;
    private final CacheManager cacheManager;
    private final AdminAuditLogger auditLogger;

    public ReviewStore(
            ProductRepository productRepository,
            ProductReviewRepository reviewRepository,
            ProductReviewReportRepository reportRepository,
            CacheManager cacheManager,
            AdminAuditLogger auditLogger) {
        this.productRepository = productRepository;
        this.reviewRepository = reviewRepository;
        this.reportRepository = reportRepository;
        this.cacheManager = cacheManager;
        this.auditLogger = auditLogger;
    }

    @Transactional
    public ProductReview createAndRecalculate(
            Long productId,
            Long orderId,
            Long orderItemId,
            String userId,
            String authorDisplayName,
            short rating,
            String content) {
        Product product = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId));

        if (reviewRepository.existsByOrderItemId(orderItemId)) {
            throw new IllegalStateException("이미 리뷰를 작성한 주문 항목입니다.");
        }

        ProductReview saved = reviewRepository.saveAndFlush(new ProductReview(
                productId, orderId, orderItemId, userId, authorDisplayName, rating, content));

        recalculateProductStats(product);
        evictProductCaches(productId);
        return saved;
    }

    @Transactional
    public void deleteByOwnerAndRecalculate(Long reviewId, String userId) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));

        // 소유자 불일치는 403 이 아니라 404 를 반환한다(존재 여부 노출 차단, ~/msa/AGENTS.md §3).
        // 탈퇴한 회원의 리뷰는 user_id 가 null 이라 누구의 것도 아니다(gateway#446).
        if (review.getUserId() == null || !review.getUserId().equals(userId)) {
            throw new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId);
        }

        Long productId = review.getProductId();
        Product product = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId));

        reviewRepository.delete(review);
        reviewRepository.flush();

        recalculateProductStats(product);
        evictProductCaches(productId);
    }

    @Transactional
    public ReportReviewResponse reportIdempotently(Long reviewId, String reporterSub, String reason) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));

        if (reportRepository.existsByReviewIdAndReporterSub(reviewId, reporterSub)) {
            return new ReportReviewResponse(reviewId, review.getReportCount(), true);
        }

        try {
            reportRepository.saveAndFlush(new ProductReviewReport(reviewId, reporterSub, reason));
        } catch (DataIntegrityViolationException e) {
            // 동시 중복 신고 레이스도 멱등하게 처리한다.
            int currentCount = (int) reportRepository.countByReviewId(reviewId);
            return new ReportReviewResponse(reviewId, currentCount, true);
        }

        int newCount = (int) reportRepository.countByReviewId(reviewId);
        review.setReportCount(newCount);
        reviewRepository.saveAndFlush(review);
        return new ReportReviewResponse(reviewId, newCount, false);
    }

    @Transactional
    public ProductReview updateVisibilityAndRecalculate(
            Long reviewId,
            ReviewStatus targetStatus,
            String reason,
            AdminPrincipal admin) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));

        Long productId = review.getProductId();
        Product product = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId));

        review.setStatus(targetStatus);
        review.setHiddenReason(targetStatus == ReviewStatus.HIDDEN ? reason : null);
        ProductReview updated = reviewRepository.saveAndFlush(review);

        recalculateProductStats(product);
        evictProductCaches(productId);

        String action = targetStatus == ReviewStatus.HIDDEN ? "REVIEW_HIDE" : "REVIEW_UNHIDE";
        String summary = "productId=" + productId + ", status=" + targetStatus.name()
                + (reason != null && !reason.isBlank() ? ", reason=" + reason : "");
        auditLogger.record(admin, action, "REVIEW", String.valueOf(reviewId), summary);
        return updated;
    }

    private void recalculateProductStats(Product product) {
        ReviewStatsRow stats = reviewRepository.aggregateVisibleStats(product.getId());
        long count = stats != null ? stats.getReviewCount() : 0L;
        Double avg = stats != null ? stats.getRatingAvg() : null;

        product.setReviewCount((int) count);
        if (count == 0L || avg == null) {
            product.setRatingAvg(null);
        } else {
            product.setRatingAvg(BigDecimal.valueOf(avg).setScale(1, RoundingMode.HALF_UP));
        }
        productRepository.save(product);
    }

    private void evictProductCaches(Long productId) {
        Cache productCache = cacheManager.getCache(CacheNames.PRODUCT);
        if (productCache != null) {
            productCache.evict(productId);
        }
        for (String name : new String[] { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
