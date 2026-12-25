package com.dh.product.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "banners")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Banner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String title;
    
    private String subtitle;
    
    @Column(length = 500)
    private String imageUrl;
    
    @Column(length = 500)
    private String link;
    
    @Column(length = 50)
    private String bgColor;

    private Integer sortOrder;
    
    private Boolean isActive;

    // 데모 시드 여부(V8, gateway#447). 새로 등록하는 배너는 기본값 false 다.
    @Column(name = "is_demo", nullable = false)
    private boolean demo = false;

    /** 노출 시작 시각. null 이면 제한 없음. */
    private Instant startsAt;

    /** 노출 종료 시각(이 시각부터 안 보인다). null 이면 제한 없음. */
    private Instant endsAt;

    /** 생성 요청의 Idempotency-Key. 같은 키로 다시 온 생성 요청이 배너를 하나 더 만들지 않게 한다. */
    @Column(length = 64, updatable = false)
    private String idempotencyKey;

    @Builder
    public Banner(String title, String subtitle, String imageUrl, String link, String bgColor, Integer sortOrder,
            Boolean isActive, Instant startsAt, Instant endsAt, String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
        update(title, subtitle, imageUrl, link, bgColor, sortOrder, isActive, startsAt, endsAt);
    }

    public final void update(String title, String subtitle, String imageUrl, String link, String bgColor,
            Integer sortOrder, Boolean isActive, Instant startsAt, Instant endsAt) {
        this.title = title;
        this.subtitle = subtitle;
        this.imageUrl = imageUrl;
        this.link = link;
        this.bgColor = bgColor;
        this.sortOrder = sortOrder;
        this.isActive = isActive;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
    }
}
