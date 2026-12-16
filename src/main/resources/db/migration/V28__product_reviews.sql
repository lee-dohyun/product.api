-- 상품 리뷰 및 리뷰 신고 테이블 (gateway#333).
-- 구매 확정(DELIVERED) 주문 항목당 1건의 리뷰만 허용한다(UNIQUE order_item_id).
-- 평점 집계(products.rating_avg, products.review_count)는 VISIBLE 상태 리뷰만 반영한다.
CREATE TABLE product_reviews (
    id BIGSERIAL PRIMARY KEY,
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    order_id BIGINT NOT NULL,
    order_item_id BIGINT NOT NULL,
    user_id VARCHAR(128) NOT NULL,
    author_display_name VARCHAR(64),
    rating SMALLINT NOT NULL CHECK (rating BETWEEN 1 AND 5),
    content TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'VISIBLE' CHECK (status IN ('VISIBLE', 'HIDDEN')),
    report_count INT NOT NULL DEFAULT 0,
    hidden_reason VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_product_reviews_order_item UNIQUE (order_item_id)
);

CREATE INDEX idx_product_reviews_product_status_created
    ON product_reviews (product_id, status, created_at DESC);

CREATE INDEX idx_product_reviews_user_created
    ON product_reviews (user_id, created_at DESC);

CREATE TABLE product_review_reports (
    id BIGSERIAL PRIMARY KEY,
    review_id BIGINT NOT NULL REFERENCES product_reviews(id) ON DELETE CASCADE,
    reporter_sub VARCHAR(128) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_product_review_reports_review_reporter UNIQUE (review_id, reporter_sub)
);
