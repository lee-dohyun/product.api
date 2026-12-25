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
 * 고객이 등록한 상품 Q&amp;A 문의 엔티티 (gateway#461).
 *
 * <p>외부 URL·응답에는 순번 PK({@code id})가 아니라 {@code public_id}(UUID)만 노출하며,
 * {@code user_id} 는 불변 Keycloak {@code sub} 만 저장한다.
 */
@Entity
@Table(name = "product_questions")
@Getter
@Setter
@NoArgsConstructor
public class ProductQuestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, updatable = false)
    private UUID publicId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "user_id", nullable = false, length = 128)
    private String userId;

    @Column(name = "author_display_name", nullable = false, length = 64)
    private String authorDisplayName;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "secret", nullable = false)
    private boolean secret = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private QuestionStatus status = QuestionStatus.OPEN;

    @Column(name = "answer_content", columnDefinition = "TEXT")
    private String answerContent;

    @Column(name = "answered_by_sub", length = 128)
    private String answeredBySub;

    @Enumerated(EnumType.STRING)
    @Column(name = "answered_by_role", length = 16)
    private QuestionAnswerRole answeredByRole;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public ProductQuestion(
            Long productId,
            String userId,
            String authorDisplayName,
            String title,
            String content,
            boolean secret) {
        this.productId = productId;
        this.userId = userId;
        this.authorDisplayName = authorDisplayName;
        this.title = title;
        this.content = content;
        this.secret = secret;
        this.status = QuestionStatus.OPEN;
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
