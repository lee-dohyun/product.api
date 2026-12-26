package com.dh.product.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.ProductQuestion;
import com.dh.product.domain.QuestionStatus;

/** 상품 Q&amp;A 리포지토리 (gateway#461). */
public interface ProductQuestionRepository
        extends JpaRepository<ProductQuestion, Long>, JpaSpecificationExecutor<ProductQuestion> {

    Optional<ProductQuestion> findByPublicId(UUID publicId);

    Page<ProductQuestion> findByProductIdOrderByCreatedAtDescIdDesc(Long productId, Pageable pageable);

    Page<ProductQuestion> findByUserIdOrderByCreatedAtDescIdDesc(String userId, Pageable pageable);

    @Query("""
            select q from ProductQuestion q
            join com.dh.product.domain.Product p on p.id = q.productId
            where p.seller.id = :sellerId
            order by q.createdAt desc, q.id desc
            """)
    Page<ProductQuestion> findBySellerId(@Param("sellerId") Long sellerId, Pageable pageable);

    @Query("""
            select q from ProductQuestion q
            join com.dh.product.domain.Product p on p.id = q.productId
            where p.seller.id = :sellerId
              and q.status = :status
            order by q.createdAt desc, q.id desc
            """)
    Page<ProductQuestion> findBySellerIdAndStatus(
            @Param("sellerId") Long sellerId,
            @Param("status") QuestionStatus status,
            Pageable pageable);
}
