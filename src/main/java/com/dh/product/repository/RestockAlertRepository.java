package com.dh.product.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.RestockAlert;
import com.dh.product.domain.RestockAlertStatus;

/** 재입고 알림 리포지토리 (gateway#462). */
public interface RestockAlertRepository extends JpaRepository<RestockAlert, Long> {

    Optional<RestockAlert> findByUserIdAndVariantIdAndStatus(
            String userId, Long variantId, RestockAlertStatus status);

    List<RestockAlert> findByVariantIdAndStatusOrderByIdAsc(Long variantId, RestockAlertStatus status);

    List<RestockAlert> findByUserIdAndProductIdAndStatus(
            String userId, Long productId, RestockAlertStatus status);

    List<RestockAlert> findByUserIdAndStatusOrderByCreatedAtDescIdDesc(String userId, RestockAlertStatus status);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update RestockAlert a
            set a.status = com.dh.product.domain.RestockAlertStatus.NOTIFIED,
                a.notifiedAt = :now,
                a.updatedAt = :now
            where a.id = :id
              and a.status = com.dh.product.domain.RestockAlertStatus.ACTIVE
            """)
    int markNotifiedIfActive(@Param("id") Long id, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update RestockAlert a
            set a.status = com.dh.product.domain.RestockAlertStatus.CANCELLED,
                a.updatedAt = :now
            where a.userId = :userId
              and a.variantId = :variantId
              and a.status = com.dh.product.domain.RestockAlertStatus.ACTIVE
            """)
    int cancelActive(
            @Param("userId") String userId,
            @Param("variantId") Long variantId,
            @Param("now") Instant now);
}
