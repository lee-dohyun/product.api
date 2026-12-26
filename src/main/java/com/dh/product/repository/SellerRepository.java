package com.dh.product.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;

import jakarta.persistence.LockModeType;

public interface SellerRepository extends JpaRepository<Seller, Long> {
    List<Seller> findByStatus(SellerStatus status);

    /** 행을 잠근다 — 재신청이 담당자의 심사 시작과 겹쳐 상태를 되돌리지 않게 한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Seller s where s.signupApplicationId = :applicationId")
    Optional<Seller> findBySignupApplicationIdForUpdate(@Param("applicationId") UUID applicationId);
}
