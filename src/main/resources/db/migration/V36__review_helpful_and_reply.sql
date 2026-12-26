-- gateway#465: 상품 리뷰 도움이 돼요 투표 및 판매자/관리자 공식 답글 컬럼 추가
ALTER TABLE product_reviews
    ADD COLUMN helpful_count INTEGER NOT NULL DEFAULT 0 CHECK (helpful_count >= 0),
    ADD COLUMN reply_content TEXT,
    ADD COLUMN reply_author_sub VARCHAR(128),
    ADD COLUMN reply_author_type VARCHAR(16)
        CHECK (reply_author_type IS NULL OR reply_author_type IN ('ADMIN', 'SELLER')),
    ADD COLUMN replied_at TIMESTAMPTZ,
    ADD COLUMN reply_updated_at TIMESTAMPTZ;

CREATE TABLE product_review_helpful_votes (
    id BIGSERIAL PRIMARY KEY,
    review_id BIGINT NOT NULL REFERENCES product_reviews (id) ON DELETE CASCADE,
    user_id VARCHAR(128) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_review_helpful_review_user UNIQUE (review_id, user_id)
);

CREATE INDEX idx_review_helpful_user
    ON product_review_helpful_votes (user_id, created_at DESC);
