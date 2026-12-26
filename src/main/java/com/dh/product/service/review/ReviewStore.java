package com.dh.product.service.review;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.NoSuchElementException;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.CacheNames;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductReview;
import com.dh.product.domain.ProductReviewHelpfulVote;
import com.dh.product.domain.ProductReviewReport;
import com.dh.product.domain.ReviewStatus;
import com.dh.product.dto.ReviewDtos.HelpfulVoteResponse;
import com.dh.product.dto.ReviewDtos.ReportReviewResponse;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductReviewHelpfulVoteRepository;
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
    private final ProductReviewHelpfulVoteRepository helpfulVoteRepository;
    private final CacheManager cacheManager;
    private final AdminAuditLogger auditLogger;

    public ReviewStore(
            ProductRepository productRepository,
            ProductReviewRepository reviewRepository,
            ProductReviewReportRepository reportRepository,
            ProductReviewHelpfulVoteRepository helpfulVoteRepository,
            CacheManager cacheManager,
            AdminAuditLogger auditLogger) {
        this.productRepository = productRepository;
        this.reviewRepository = reviewRepository;
        this.reportRepository = reportRepository;
        this.helpfulVoteRepository = helpfulVoteRepository;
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
        if (!isOwner(review, userId)) {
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

    /** 본인 리뷰 수정 — 평점이 바뀌면 상품 행 잠금 후 평점 재계산 및 캐시 무효화(gateway#465). */
    @Transactional
    public ProductReview updateByOwnerAndRecalculate(
            Long reviewId, String userId, short newRating, String newContent) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        if (!isOwner(review, userId)) {
            throw new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId);
        }
        if (review.getStatus() == ReviewStatus.HIDDEN) {
            throw new IllegalStateException("숨김 처리된 리뷰는 수정할 수 없습니다.");
        }
        Long productId = review.getProductId();
        boolean ratingChanged = review.getRating() != newRating;
        Product product = ratingChanged
                ? productRepository.findByIdForUpdate(productId)
                        .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId))
                : null;

        review.edit(newRating, newContent);
        ProductReview saved = reviewRepository.saveAndFlush(review);

        if (product != null) {
            recalculateProductStats(product);
        }
        evictProductCaches(productId);
        return saved;
    }

    /** 도움이 돼요 멱등 투표(본인 리뷰 409, 숨김/미존재 404, gateway#465). */
    @Transactional
    public HelpfulVoteResponse voteHelpfulIdempotently(Long reviewId, String userId) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        if (review.getStatus() != ReviewStatus.VISIBLE) {
            throw new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId);
        }
        if (isOwner(review, userId)) {
            throw new IllegalStateException("본인이 작성한 리뷰에는 도움이 돼요를 누를 수 없습니다.");
        }
        if (helpfulVoteRepository.existsByReviewIdAndUserId(reviewId, userId)) {
            return new HelpfulVoteResponse(reviewId, review.getHelpfulCount(), true);
        }
        try {
            helpfulVoteRepository.saveAndFlush(new ProductReviewHelpfulVote(reviewId, userId));
        } catch (DataIntegrityViolationException e) {
            int count = (int) helpfulVoteRepository.countByReviewId(reviewId);
            return new HelpfulVoteResponse(reviewId, count, true);
        }
        int newCount = (int) helpfulVoteRepository.countByReviewId(reviewId);
        review.setHelpfulCount(newCount);
        reviewRepository.saveAndFlush(review);
        return new HelpfulVoteResponse(reviewId, newCount, true);
    }

    /** 도움이 돼요 멱등 취소(0 하한, gateway#465). */
    @Transactional
    public HelpfulVoteResponse unvoteHelpfulIdempotently(Long reviewId, String userId) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        int deleted = helpfulVoteRepository.deleteByReviewIdAndUserId(reviewId, userId);
        if (deleted > 0) {
            int newCount = (int) helpfulVoteRepository.countByReviewId(reviewId);
            review.setHelpfulCount(newCount);
            reviewRepository.saveAndFlush(review);
        }
        return new HelpfulVoteResponse(reviewId, review.getHelpfulCount(), false);
    }

    /** 관리자 공식 답글 등록/수정(gateway#465). */
    @Transactional
    public ProductReview upsertAdminReply(Long reviewId, String content, AdminPrincipal admin) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        review.applyReply(content, admin.subject(), "ADMIN", Instant.now());
        ProductReview saved = reviewRepository.saveAndFlush(review);
        auditLogger.record(admin, "REVIEW_REPLY", "REVIEW", String.valueOf(reviewId),
                "productId=" + review.getProductId() + ", authorType=ADMIN");
        return saved;
    }

    /** 관리자 공식 답글 삭제(gateway#465). */
    @Transactional
    public void deleteAdminReply(Long reviewId, AdminPrincipal admin) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        review.clearReply();
        reviewRepository.saveAndFlush(review);
        auditLogger.record(admin, "REVIEW_REPLY_DELETE", "REVIEW", String.valueOf(reviewId),
                "productId=" + review.getProductId());
    }

    /** 판매자 공식 답글 등록/수정 — 타 판매자 상품 리뷰면 404(gateway#465). */
    @Transactional
    public ProductReview upsertPartnerReply(Long reviewId, String content, PartnerPrincipal partner) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        Product product = productRepository.findById(review.getProductId())
                .filter(p -> p.getSeller().getId().equals(partner.sellerId()))
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        if (review.getStatus() != ReviewStatus.VISIBLE) {
            throw new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId);
        }
        review.applyReply(content, partner.actor(), "SELLER", Instant.now());
        ProductReview saved = reviewRepository.saveAndFlush(review);
        auditLogger.recordPartner(partner, "PARTNER_REVIEW_REPLY", "REVIEW", String.valueOf(reviewId),
                "sellerId=" + partner.sellerId() + ", productId=" + product.getId());
        return saved;
    }

    /** 판매자 공식 답글 삭제 — 타 판매자 404, ADMIN 답글 삭제 시도 409(gateway#465). */
    @Transactional
    public void deletePartnerReply(Long reviewId, PartnerPrincipal partner) {
        ProductReview review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        Product product = productRepository.findById(review.getProductId())
                .filter(p -> p.getSeller().getId().equals(partner.sellerId()))
                .orElseThrow(() -> new NoSuchElementException("리뷰를 찾을 수 없습니다: " + reviewId));
        if ("ADMIN".equals(review.getReplyAuthorType())) {
            throw new IllegalStateException("관리자 공식 답글은 판매자가 삭제할 수 없습니다.");
        }
        review.clearReply();
        reviewRepository.saveAndFlush(review);
        auditLogger.recordPartner(partner, "PARTNER_REVIEW_REPLY_DELETE", "REVIEW", String.valueOf(reviewId),
                "sellerId=" + partner.sellerId() + ", productId=" + product.getId());
    }

    /** 탈퇴한 회원의 리뷰는 {@code user_id} 가 null 이라 누구의 것도 아니다(gateway#446). */
    private static boolean isOwner(ProductReview review, String userId) {
        return review.getUserId() != null && review.getUserId().equals(userId);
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
