package com.dh.product.repository;

import java.util.Collection;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.ProductReview;
import com.dh.product.domain.ReviewStatus;

/** 상품 리뷰 조회·집계 리포지토리 (gateway#333). */
public interface ProductReviewRepository extends JpaRepository<ProductReview, Long> {

    Page<ProductReview> findByProductIdAndStatusOrderByCreatedAtDesc(
            Long productId, ReviewStatus status, Pageable pageable);

    Page<ProductReview> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);

    boolean existsByOrderItemId(Long orderItemId);

    @Query("select r.orderItemId from ProductReview r where r.orderItemId in :orderItemIds")
    Set<Long> findReviewedOrderItemIds(@Param("orderItemIds") Collection<Long> orderItemIds);

    @Query("""
            select count(r) as reviewCount, avg(r.rating) as ratingAvg
            from ProductReview r
            where r.productId = :productId
              and r.status = com.dh.product.domain.ReviewStatus.VISIBLE
            """)
    ReviewStatsRow aggregateVisibleStats(@Param("productId") Long productId);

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

    interface ReviewStatsRow {
        long getReviewCount();

        Double getRatingAvg();
    }
}
