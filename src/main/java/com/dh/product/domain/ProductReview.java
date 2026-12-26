package com.dh.product.domain;

import java.time.Instant;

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
 * 고객이 작성한 상품 리뷰 엔티티 (gateway#333).
 *
 * <p>주문 항목({@code order_item_id})당 1건만 작성할 수 있으며, {@code user_id} 는
 * 불변 Keycloak {@code sub} 만 저장한다.
 */
@Entity
@Table(name = "product_reviews")
@Getter
@Setter
@NoArgsConstructor
public class ProductReview {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "order_item_id", nullable = false, unique = true)
    private Long orderItemId;

    /** 작성자의 Keycloak {@code sub}. 탈퇴한 회원의 리뷰는 {@code null} 이다(gateway#446). */
    @Column(name = "user_id", length = 128)
    private String userId;

    @Column(name = "author_display_name", length = 64)
    private String authorDisplayName;

    @Column(name = "rating", nullable = false)
    private short rating;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private ReviewStatus status = ReviewStatus.VISIBLE;

    @Column(name = "report_count", nullable = false)
    private int reportCount = 0;

    @Column(name = "hidden_reason", length = 255)
    private String hiddenReason;

    @Column(name = "helpful_count", nullable = false)
    private int helpfulCount = 0;

    @Column(name = "reply_content", columnDefinition = "TEXT")
    private String replyContent;

    @Column(name = "reply_author_sub", length = 128)
    private String replyAuthorSub;

    @Column(name = "reply_author_type", length = 16)
    private String replyAuthorType;

    @Column(name = "replied_at")
    private Instant repliedAt;

    @Column(name = "reply_updated_at")
    private Instant replyUpdatedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public ProductReview(
            Long productId,
            Long orderId,
            Long orderItemId,
            String userId,
            String authorDisplayName,
            short rating,
            String content) {
        this.productId = productId;
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.userId = userId;
        this.authorDisplayName = authorDisplayName;
        this.rating = rating;
        this.content = content;
        this.status = ReviewStatus.VISIBLE;
        this.reportCount = 0;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void edit(short rating, String content) {
        this.rating = rating;
        this.content = content;
    }

    public void applyReply(String content, String authorSub, String authorType, Instant now) {
        this.replyContent = content;
        this.replyAuthorSub = authorSub;
        this.replyAuthorType = authorType;
        if (this.repliedAt == null) {
            this.repliedAt = now;
        }
        this.replyUpdatedAt = now;
    }

    public void clearReply() {
        this.replyContent = null;
        this.replyAuthorSub = null;
        this.replyAuthorType = null;
        this.repliedAt = null;
        this.replyUpdatedAt = null;
    }

    public void incrementHelpful() {
        this.helpfulCount += 1;
    }

    public void decrementHelpful() {
        this.helpfulCount = Math.max(0, this.helpfulCount - 1);
    }
}
