-- 재입고 알림 신청 테이블 (gateway#462).
-- 동일 사용자·variant 당 ACTIVE 신청은 1건만 허용한다(부분 유니크 인덱스).
-- 외부 URL 및 응답에는 순번 PK(id) 대신 public_id(UUID)만 노출한다.
CREATE TABLE restock_alerts (
    id BIGSERIAL PRIMARY KEY,
    public_id UUID NOT NULL DEFAULT gen_random_uuid(),
    user_id VARCHAR(128) NOT NULL,
    product_id BIGINT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    variant_id BIGINT NOT NULL REFERENCES product_variants(id) ON DELETE CASCADE,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'NOTIFIED', 'CANCELLED')),
    notified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_restock_alerts_public_id UNIQUE (public_id)
);

CREATE UNIQUE INDEX uq_restock_alerts_user_variant_active
    ON restock_alerts (user_id, variant_id) WHERE status = 'ACTIVE';

CREATE INDEX idx_restock_alerts_variant_active
    ON restock_alerts (variant_id) WHERE status = 'ACTIVE';

CREATE INDEX idx_restock_alerts_user_created
    ON restock_alerts (user_id, created_at DESC);
