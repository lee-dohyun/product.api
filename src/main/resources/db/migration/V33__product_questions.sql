-- 상품 Q&A 게시판 테이블 (gateway#461).
-- 외부 URL 및 응답에는 순번 PK(id) 대신 public_id(UUID)만 노출한다.
-- user_id 는 불변 Keycloak sub 만 저장한다.
CREATE TABLE product_questions (
    id BIGSERIAL PRIMARY KEY,
    public_id UUID NOT NULL DEFAULT gen_random_uuid(),
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    user_id VARCHAR(128) NOT NULL,
    author_display_name VARCHAR(64) NOT NULL,
    title VARCHAR(200) NOT NULL,
    content TEXT NOT NULL,
    secret BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'ANSWERED')),
    answer_content TEXT,
    answered_by_sub VARCHAR(128),
    answered_by_role VARCHAR(16) CHECK (answered_by_role IS NULL OR answered_by_role IN ('ADMIN', 'SELLER')),
    answered_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_product_questions_public_id UNIQUE (public_id)
);

CREATE INDEX idx_product_questions_product_created
    ON product_questions (product_id, created_at DESC);

CREATE INDEX idx_product_questions_user_created
    ON product_questions (user_id, created_at DESC);

CREATE INDEX idx_product_questions_status_created
    ON product_questions (status, created_at DESC);
