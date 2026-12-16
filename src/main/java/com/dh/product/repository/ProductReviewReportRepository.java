package com.dh.product.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.dh.product.domain.ProductReviewReport;

/** 상품 리뷰 신고 리포지토리 (gateway#333). */
public interface ProductReviewReportRepository extends JpaRepository<ProductReviewReport, Long> {

    boolean existsByReviewIdAndReporterSub(Long reviewId, String reporterSub);

    long countByReviewId(Long reviewId);
}
