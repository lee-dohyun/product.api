package com.dh.product.service.review;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductReview;
import com.dh.product.domain.ReviewStatus;
import com.dh.product.dto.ReviewDtos.AdminReviewResponse;
import com.dh.product.dto.ReviewDtos.CreateReviewRequest;
import com.dh.product.dto.ReviewDtos.EligibleReviewItemResponse;
import com.dh.product.dto.ReviewDtos.HelpfulVoteResponse;
import com.dh.product.dto.ReviewDtos.PartnerReviewResponse;
import com.dh.product.dto.ReviewDtos.ProductReviewPageResponse;
import com.dh.product.dto.ReviewDtos.ReportReviewResponse;
import com.dh.product.dto.ReviewDtos.ReviewResponse;
import com.dh.product.dto.ReviewDtos.UpdateReviewRequest;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductReviewHelpfulVoteRepository;
import com.dh.product.repository.ProductReviewRepository;
import com.dh.product.repository.ProductReviewRepository.RatingCountRow;
import com.dh.product.service.review.OrderReviewClient.EligibilityCheck;
import com.dh.product.service.review.OrderReviewClient.EligibleOrderItem;

/**
 * 상품 리뷰 비즈니스 로직 (gateway#333).
 *
 * <p><b>트랜잭션 경계 주의</b>: 이 클래스에는 클래스 레벨 {@code @Transactional} 을 두지 않는다.
 * {@link OrderReviewClient} 원격 HTTP 호출을 먼저 마친 뒤, DB 쓰기와 평점 집계만
 * {@link ReviewStore} 의 짧은 트랜잭션 안에서 실행한다.
 */
@Service
public class ReviewService {

    private static final int MAX_CONTENT_LENGTH = 2000;
    private static final int MIN_EDIT_CONTENT_LENGTH = 10;
    private static final int MAX_REASON_LENGTH = 255;
    private static final int MAX_AUTHOR_NAME_LENGTH = 64;

    private final ProductRepository productRepository;
    private final ProductReviewRepository reviewRepository;
    private final ProductReviewHelpfulVoteRepository helpfulVoteRepository;
    private final OrderReviewClient orderReviewClient;
    private final ReviewStore reviewStore;

    public ReviewService(
            ProductRepository productRepository,
            ProductReviewRepository reviewRepository,
            ProductReviewHelpfulVoteRepository helpfulVoteRepository,
            OrderReviewClient orderReviewClient,
            ReviewStore reviewStore) {
        this.productRepository = productRepository;
        this.reviewRepository = reviewRepository;
        this.helpfulVoteRepository = helpfulVoteRepository;
        this.orderReviewClient = orderReviewClient;
        this.reviewStore = reviewStore;
    }

    public ProductReviewPageResponse getProductReviews(Long productId, Pageable pageable) {
        return getProductReviews(productId, pageable, null, null, null);
    }

    public ProductReviewPageResponse getProductReviews(
            Long productId, Pageable pageable, String sortParam, Integer ratingFilter) {
        return getProductReviews(productId, pageable, sortParam, ratingFilter, null);
    }

    /**
     * 상품별 VISIBLE 리뷰를 정렬({@code latest}, {@code rating_desc}, {@code rating_asc}) 및 별점(1~5)으로
     * 조회하고, 필터와 무관한 전체 별점 분포({@code ratingCounts})와 호출자 기준 {@code mine}/{@code helpfulByMe} 를
     * 함께 돌려준다(product.api#177, gateway#465).
     */
    public ProductReviewPageResponse getProductReviews(
            Long productId, Pageable pageable, String sortParam, Integer ratingFilter, String callerUserId) {
        if (ratingFilter != null && (ratingFilter < 1 || ratingFilter > 5)) {
            throw new InvalidReviewRequestException("별점 필터는 1에서 5 사이의 정수여야 합니다.");
        }
        Sort resolvedSort = resolveSort(sortParam);
        PageRequest sortedPage = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), resolvedSort);

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new NoSuchElementException("상품을 찾을 수 없습니다: " + productId));

        Page<ProductReview> page = ratingFilter != null
                ? reviewRepository.findByProductIdAndStatusAndRating(
                        productId, ReviewStatus.VISIBLE, ratingFilter.shortValue(), sortedPage)
                : reviewRepository.findByProductIdAndStatus(productId, ReviewStatus.VISIBLE, sortedPage);

        Map<Integer, Long> ratingCounts = new LinkedHashMap<>();
        for (int star = 1; star <= 5; star++) {
            ratingCounts.put(star, 0L);
        }
        for (RatingCountRow row : reviewRepository.countVisibleByRating(productId)) {
            int star = row.getRating();
            if (star >= 1 && star <= 5) {
                ratingCounts.put(star, row.getCnt());
            }
        }

        String normalizedCaller = callerUserId != null && !callerUserId.isBlank() ? callerUserId.trim() : null;
        Set<Long> votedIds = Set.of();
        if (normalizedCaller != null && !page.getContent().isEmpty()) {
            List<Long> reviewIds = page.getContent().stream().map(ProductReview::getId).toList();
            votedIds = helpfulVoteRepository.findVotedReviewIds(normalizedCaller, reviewIds);
        }
        final Set<Long> voted = votedIds;

        List<ReviewResponse> items = page.getContent().stream()
                .map(r -> ReviewResponse.from(
                        r,
                        voted.contains(r.getId()),
                        normalizedCaller != null && normalizedCaller.equals(r.getUserId())))
                .toList();
        return new ProductReviewPageResponse(
                productId,
                product.getRatingAvg(),
                product.getReviewCount(),
                page.getTotalElements(),
                page.getNumber(),
                page.getSize(),
                items,
                ratingCounts);
    }

    private static Sort resolveSort(String sortParam) {
        if (sortParam == null || sortParam.isBlank() || "latest".equals(sortParam)) {
            return Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"));
        }
        return switch (sortParam) {
            case "rating_desc" -> Sort.by(Sort.Direction.DESC, "rating")
                    .and(Sort.by(Sort.Direction.DESC, "createdAt"));
            case "rating_asc" -> Sort.by(Sort.Direction.ASC, "rating")
                    .and(Sort.by(Sort.Direction.DESC, "createdAt"));
            default -> throw new InvalidReviewRequestException(
                    "sort must be one of latest, rating_desc, rating_asc");
        };
    }

    public List<EligibleReviewItemResponse> getEligibleOrderItems(String userId, Long productId) {
        if (!productRepository.existsById(productId)) {
            throw new NoSuchElementException("상품을 찾을 수 없습니다: " + productId);
        }
        // 트랜잭션 밖에서 order.api 호출
        List<EligibleOrderItem> delivered = orderReviewClient.listEligibleItems(userId, productId);
        if (delivered.isEmpty()) {
            return List.of();
        }
        List<Long> orderItemIds = delivered.stream().map(EligibleOrderItem::orderItemId).toList();
        Set<Long> alreadyReviewed = reviewRepository.findReviewedOrderItemIds(orderItemIds);

        return delivered.stream()
                .filter(item -> !alreadyReviewed.contains(item.orderItemId()))
                .map(item -> new EligibleReviewItemResponse(
                        item.orderId(),
                        item.orderItemId(),
                        item.productId(),
                        item.variantId(),
                        item.deliveredAt(),
                        item.createdAt()))
                .toList();
    }

    public ReviewResponse createReview(
            Long productId,
            String userId,
            String headerDisplayName,
            CreateReviewRequest req) {
        if (req == null) {
            throw new InvalidReviewRequestException("리뷰 요청 본문이 비어 있습니다.");
        }
        if (req.orderItemId() == null) {
            throw new InvalidReviewRequestException("주문 항목(orderItemId)은 필수입니다.");
        }
        if (req.rating() == null || req.rating() < 1 || req.rating() > 5) {
            throw new InvalidReviewRequestException("별점은 1에서 5 사이의 정수여야 합니다.");
        }
        String content = req.content() == null ? "" : req.content().trim();
        if (content.isEmpty()) {
            throw new InvalidReviewRequestException("리뷰 내용을 입력해 주세요.");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new InvalidReviewRequestException("리뷰 내용은 " + MAX_CONTENT_LENGTH + "자를 초과할 수 없습니다.");
        }

        // 1단계: 트랜잭션 바깥에서 order.api 로 구매 확정 여부 검증
        EligibilityCheck check = orderReviewClient.checkEligibility(req.orderItemId(), userId, productId);
        if (check == null || !check.eligible()) {
            String reason = check != null && check.reason() != null ? check.reason() : "INELIGIBLE";
            throw new ReviewIneligibleException(reason, "배송 완료된 본인 구매 상품만 리뷰를 작성할 수 있습니다.");
        }

        // 클라이언트가 보낸 authorDisplayName 은 "관리자"/"공식판매자" 사칭에 악용될 수 있으므로 무시한다(product.api#177).
        String displayName = resolveDisplayName(headerDisplayName);

        // 2단계: 짧은 DB 트랜잭션 안에서 저장 + 상품 평점 집계 + 캐시 무효화
        ProductReview saved = reviewStore.createAndRecalculate(
                productId,
                check.orderId(),
                check.orderItemId(),
                userId,
                displayName,
                req.rating().shortValue(),
                content);
        return ReviewResponse.from(saved, false, true);
    }

    public Page<ReviewResponse> getMyReviews(String userId, Pageable pageable) {
        return reviewRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable)
                .map(r -> ReviewResponse.from(r, false, true));
    }

    public void deleteMyReview(Long reviewId, String userId) {
        reviewStore.deleteByOwnerAndRecalculate(reviewId, userId);
    }

    public ReviewResponse updateMyReview(Long reviewId, String userId, UpdateReviewRequest req) {
        if (req == null) {
            throw new InvalidReviewRequestException("리뷰 수정 요청 본문이 비어 있습니다.");
        }
        if (req.rating() == null || req.rating() < 1 || req.rating() > 5) {
            throw new InvalidReviewRequestException("별점은 1에서 5 사이의 정수여야 합니다.");
        }
        String content = req.content() == null ? "" : req.content().trim();
        if (content.length() < MIN_EDIT_CONTENT_LENGTH) {
            throw new InvalidReviewRequestException(
                    "리뷰 내용은 " + MIN_EDIT_CONTENT_LENGTH + "자 이상 입력해 주세요.");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new InvalidReviewRequestException("리뷰 내용은 " + MAX_CONTENT_LENGTH + "자를 초과할 수 없습니다.");
        }
        ProductReview updated = reviewStore.updateByOwnerAndRecalculate(
                reviewId, userId, req.rating().shortValue(), content);
        return ReviewResponse.from(updated, false, true);
    }

    public HelpfulVoteResponse voteHelpful(Long reviewId, String userId) {
        return reviewStore.voteHelpfulIdempotently(reviewId, userId);
    }

    public HelpfulVoteResponse unvoteHelpful(Long reviewId, String userId) {
        return reviewStore.unvoteHelpfulIdempotently(reviewId, userId);
    }

    public AdminReviewResponse upsertAdminReply(Long reviewId, String rawContent, AdminPrincipal admin) {
        String content = validateReplyContent(rawContent);
        return AdminReviewResponse.from(reviewStore.upsertAdminReply(reviewId, content, admin));
    }

    public void deleteAdminReply(Long reviewId, AdminPrincipal admin) {
        reviewStore.deleteAdminReply(reviewId, admin);
    }

    public Page<PartnerReviewResponse> listPartnerReviews(
            Long sellerId, Long productId, Boolean replied, Pageable pageable) {
        Page<ProductReview> page = reviewRepository.findForPartner(sellerId, productId, replied, pageable);
        Set<Long> productIds = page.getContent().stream()
                .map(ProductReview::getProductId)
                .collect(Collectors.toSet());
        Map<Long, String> names = productIds.isEmpty()
                ? Map.of()
                : productRepository.findAllById(productIds).stream()
                        .collect(Collectors.toMap(Product::getId, Product::getName));
        return page.map(r -> toPartnerResponse(r, names.getOrDefault(r.getProductId(), "")));
    }

    public PartnerReviewResponse upsertPartnerReply(Long reviewId, String rawContent, PartnerPrincipal partner) {
        String content = validateReplyContent(rawContent);
        ProductReview saved = reviewStore.upsertPartnerReply(reviewId, content, partner);
        String productName = productRepository.findById(saved.getProductId())
                .map(Product::getName)
                .orElse("");
        return toPartnerResponse(saved, productName);
    }

    public void deletePartnerReply(Long reviewId, PartnerPrincipal partner) {
        reviewStore.deletePartnerReply(reviewId, partner);
    }

    private static String validateReplyContent(String rawContent) {
        String content = rawContent == null ? "" : rawContent.trim();
        if (content.isEmpty()) {
            throw new InvalidReviewRequestException("답글 내용을 입력해 주세요.");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new InvalidReviewRequestException("답글 내용은 " + MAX_CONTENT_LENGTH + "자를 초과할 수 없습니다.");
        }
        return content;
    }

    private static PartnerReviewResponse toPartnerResponse(ProductReview r, String productName) {
        return new PartnerReviewResponse(
                r.getId(),
                r.getProductId(),
                productName,
                r.getAuthorDisplayName(),
                r.getRating(),
                r.getContent(),
                r.getHelpfulCount(),
                r.getReplyContent(),
                r.getReplyAuthorType(),
                r.getRepliedAt(),
                r.getReplyUpdatedAt(),
                r.getCreatedAt());
    }

    public ReportReviewResponse reportReview(Long reviewId, String reporterSub, String rawReason) {
        String reason = rawReason == null ? "" : rawReason.trim();
        if (reason.isEmpty()) {
            throw new InvalidReviewRequestException("신고 사유를 입력해 주세요.");
        }
        if (reason.length() > MAX_REASON_LENGTH) {
            reason = reason.substring(0, MAX_REASON_LENGTH);
        }
        return reviewStore.reportIdempotently(reviewId, reporterSub, reason);
    }

    public Page<AdminReviewResponse> listAdminReviews(
            String rawStatus,
            boolean reportedOnly,
            Pageable pageable) {
        ReviewStatus status = null;
        if (rawStatus != null && !rawStatus.isBlank()) {
            try {
                status = ReviewStatus.valueOf(rawStatus.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new InvalidReviewRequestException("유효하지 않은 리뷰 상태입니다: " + rawStatus);
            }
        }
        return reviewRepository.findForAdminModeration(status, reportedOnly, pageable)
                .map(AdminReviewResponse::from);
    }

    public AdminReviewResponse updateVisibility(
            Long reviewId,
            String rawStatus,
            String rawReason,
            AdminPrincipal admin) {
        if (rawStatus == null || rawStatus.isBlank()) {
            throw new InvalidReviewRequestException("변경할 상태(VISIBLE 또는 HIDDEN)는 필수입니다.");
        }
        ReviewStatus targetStatus;
        try {
            targetStatus = ReviewStatus.valueOf(rawStatus.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new InvalidReviewRequestException("유효하지 않은 리뷰 상태입니다: " + rawStatus);
        }
        String reason = rawReason == null ? null : rawReason.trim();
        if (reason != null && reason.length() > MAX_REASON_LENGTH) {
            reason = reason.substring(0, MAX_REASON_LENGTH);
        }
        ProductReview updated = reviewStore.updateVisibilityAndRecalculate(reviewId, targetStatus, reason, admin);
        return AdminReviewResponse.from(updated);
    }

    /** 게이트웨이가 검증한 {@code X-User-Name} 헤더만 신뢰해 표시명을 정한다(product.api#177). */
    private static String resolveDisplayName(String headerName) {
        String candidate = headerName != null && !headerName.isBlank() ? headerName.trim() : null;
        if (candidate == null) {
            return "구매고객";
        }
        return candidate.length() <= MAX_AUTHOR_NAME_LENGTH
                ? candidate
                : candidate.substring(0, MAX_AUTHOR_NAME_LENGTH);
    }
}
