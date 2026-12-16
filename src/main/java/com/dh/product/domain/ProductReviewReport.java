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
 * 상품 리뷰 신고 내역 (gateway#333).
 *
 * <p>{@code (review_id, reporter_sub)} 유니크 제약으로 동일 사용자의 중복 신고를 멱등하게 막는다.
 */
@Entity
@Table(name = "product_review_reports")
@Getter
@NoArgsConstructor
public class ProductReviewReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "review_id", nullable = false)
    private Long reviewId;

    @Column(name = "reporter_sub", nullable = false, length = 128)
    private String reporterSub;

    @Column(name = "reason", nullable = false, length = 255)
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public ProductReviewReport(Long reviewId, String reporterSub, String reason) {
        this.reviewId = reviewId;
        this.reporterSub = reporterSub;
        this.reason = reason;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
