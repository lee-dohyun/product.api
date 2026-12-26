package com.dh.product.repository;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.ProductReview;
import com.dh.product.domain.ReviewStatus;

/** 상품 리뷰 조회·집계 리포지토리 (gateway#333, product.api#177). */
public interface ProductReviewRepository extends JpaRepository<ProductReview, Long> {

    Page<ProductReview> findByProductIdAndStatusOrderByCreatedAtDesc(
            Long productId, ReviewStatus status, Pageable pageable);

    Page<ProductReview> findByProductIdAndStatus(
            Long productId, ReviewStatus status, Pageable pageable);

    Page<ProductReview> findByProductIdAndStatusAndRating(
            Long productId, ReviewStatus status, short rating, Pageable pageable);

    Page<ProductReview> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);

    boolean existsByOrderItemId(Long orderItemId);

    /** 회원 탈퇴 — 작성자 이름과 회원 연결만 지우고 별점·내용은 남긴다(gateway#446). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ProductReview r set r.userId = null, r.authorDisplayName = null where r.userId = :userId")
    int anonymizeByUserId(@Param("userId") String userId);

    @Query("select r.orderItemId from ProductReview r where r.orderItemId in :orderItemIds")
    Set<Long> findReviewedOrderItemIds(@Param("orderItemIds") Collection<Long> orderItemIds);

    @Query("""
            select count(r) as reviewCount, avg(r.rating) as ratingAvg
            from ProductReview r
            where r.productId = :productId
              and r.status = com.dh.product.domain.ReviewStatus.VISIBLE
            """)
    ReviewStatsRow aggregateVisibleStats(@Param("productId") Long productId);

    /**
     * 공개(VISIBLE) 리뷰의 별점별 건수 분포를 집계한다(product.api#177).
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @Query("""
            select r.rating as rating, count(r) as cnt
            from ProductReview r
            where r.productId = :productId
              and r.status = com.dh.product.domain.ReviewStatus.VISIBLE
            group by r.rating
            """)
    List<RatingCountRow> countVisibleByRating(@Param("productId") Long productId);

    @Query("""
            select r from ProductReview r
            where (:status is null or r.status = :status)
              and (:reportedOnly = false or r.reportCount > 0)
            order by r.reportCount desc, r.createdAt desc
            """)
    Page<ProductReview> findForAdminModeration(
            @Param("status") ReviewStatus status,
            @Param("reportedOnly") boolean reportedOnly,
            Pageable pageable);

    @Query("""
            select r from ProductReview r, Product p
            where r.productId = p.id
              and p.seller.id = :sellerId
              and r.status = com.dh.product.domain.ReviewStatus.VISIBLE
              and (:productId is null or r.productId = :productId)
              and (:replied is null
                   or (:replied = true and r.replyContent is not null)
                   or (:replied = false and r.replyContent is null))
            order by r.createdAt desc, r.id desc
            """)
    Page<ProductReview> findForPartner(
            @Param("sellerId") Long sellerId,
            @Param("productId") Long productId,
            @Param("replied") Boolean replied,
            Pageable pageable);

    interface ReviewStatsRow {
        long getReviewCount();

        Double getRatingAvg();
    }

    interface RatingCountRow {
        short getRating();

        long getCnt();
    }
}
