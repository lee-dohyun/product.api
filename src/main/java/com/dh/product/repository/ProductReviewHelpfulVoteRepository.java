package com.dh.product.repository;

import java.util.Collection;
import java.util.Set;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.ProductReviewHelpfulVote;

/** 상품 리뷰 도움이 돼요 투표 리포지토리 (gateway#465). */
public interface ProductReviewHelpfulVoteRepository extends JpaRepository<ProductReviewHelpfulVote, Long> {

    boolean existsByReviewIdAndUserId(Long reviewId, String userId);

    @Query("""
            select v.reviewId from ProductReviewHelpfulVote v
            where v.userId = :userId and v.reviewId in :reviewIds
            """)
    Set<Long> findVotedReviewIds(
            @Param("userId") String userId,
            @Param("reviewIds") Collection<Long> reviewIds);

    long countByReviewId(Long reviewId);

    @Modifying
    @Query("delete from ProductReviewHelpfulVote v where v.reviewId = :reviewId and v.userId = :userId")
    int deleteByReviewIdAndUserId(
            @Param("reviewId") Long reviewId,
            @Param("userId") String userId);
}
