package com.dh.product.domain;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 고객 재입고 알림 신청 엔티티 (gateway#462).
 *
 * <p>동일 {@code (user_id, variant_id)} 조합의 {@code ACTIVE} 신청은 DB 부분 유니크 인덱스
 * ({@code uq_restock_alerts_user_variant_active})가 1건으로 제한한다.
 */
@Entity
@Table(name = "restock_alerts")
@Getter
@Setter
@NoArgsConstructor
public class RestockAlert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, updatable = false)
    private UUID publicId;

    @Column(name = "user_id", nullable = false, length = 128)
    private String userId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "variant_id", nullable = false)
    private Long variantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private RestockAlertStatus status = RestockAlertStatus.ACTIVE;

    @Column(name = "notified_at")
    private Instant notifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public RestockAlert(String userId, Long productId, Long variantId) {
        this.userId = userId;
        this.productId = productId;
        this.variantId = variantId;
        this.status = RestockAlertStatus.ACTIVE;
    }

    @PrePersist
    void onCreate() {
        if (this.publicId == null) {
            this.publicId = UUID.randomUUID();
        }
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
