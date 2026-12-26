package com.dh.product.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 상품 리뷰 도움이 돼요 투표 엔티티 (gateway#465).
 *
 * <p>{@code (review_id, user_id)} 유니크 제약으로 1인 1회 멱등 투표를 DB 레벨에서 보장한다.
 */
@Entity
@Table(name = "product_review_helpful_votes")
@Getter
@NoArgsConstructor
public class ProductReviewHelpfulVote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "review_id", nullable = false)
    private Long reviewId;

    @Column(name = "user_id", nullable = false, length = 128)
    private String userId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public ProductReviewHelpfulVote(Long reviewId, String userId) {
        this.reviewId = reviewId;
        this.userId = userId;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
