package com.dh.product.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductSubmission;
import com.dh.product.domain.SubmissionStatus;

public interface ProductSubmissionRepository extends JpaRepository<ProductSubmission, Long> {
    List<ProductSubmission> findByStatusOrderByIdDesc(SubmissionStatus status);

    List<ProductSubmission> findByProductIdOrderByIdDesc(Long productId);

    /** 파트너 목록(product.api#78) - 상품 여러 개의 제출 이력을 한 번에. 상품별 최신은 호출부가 id 최대값으로 고른다. */
    List<ProductSubmission> findByProductIdIn(Collection<Long> productIds);

    /**
     * 판매자 상품 수를 (상품 상태, 최근 검수 상태)별로 센다(partner.front#53). 제출 이력이 없으면 검수 상태는 null.
     * 최근 제출 = id 최대 — 목록이 보여 주는 값과 같은 기준이다.
     */
    @Query("""
            SELECT p.status AS status, s.status AS submissionStatus, COUNT(p) AS count
            FROM Product p
            LEFT JOIN ProductSubmission s ON s.product = p
                 AND s.id = (SELECT MAX(s2.id) FROM ProductSubmission s2 WHERE s2.product = p)
            WHERE p.seller.id = :sellerId
            GROUP BY p.status, s.status
            """)
    List<StatusCount> countBySellerGroupedByStatus(@Param("sellerId") Long sellerId);

    interface StatusCount {
        ProductStatus getStatus();

        SubmissionStatus getSubmissionStatus();

        long getCount();
    }
}
