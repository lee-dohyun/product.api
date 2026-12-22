package com.dh.product.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.Banner;

public interface BannerRepository extends JpaRepository<Banner, Long> {

    /** {@code now} 에 고객에게 보이는 배너 - 활성이고 노출 기간 안. */
    @Query("""
            SELECT b FROM Banner b
            WHERE b.isActive = TRUE
              AND (b.startsAt IS NULL OR b.startsAt <= :now)
              AND (b.endsAt IS NULL OR b.endsAt > :now)
            ORDER BY b.sortOrder ASC, b.id ASC
            """)
    List<Banner> findVisible(@Param("now") Instant now);

    List<Banner> findAllByOrderBySortOrderAscIdAsc();

    Optional<Banner> findByIdempotencyKey(String idempotencyKey);
}
