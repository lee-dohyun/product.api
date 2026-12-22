-- 배너 관리(gateway#415): 노출 기간과 생성 요청 중복 방지 키.
-- 기간의 NULL 은 "제한 없음"이다. 기존 배너는 전부 NULL 로 남아 지금처럼 계속 노출된다.
ALTER TABLE banners ADD COLUMN starts_at TIMESTAMPTZ;
ALTER TABLE banners ADD COLUMN ends_at TIMESTAMPTZ;
ALTER TABLE banners ADD COLUMN idempotency_key VARCHAR(64);

ALTER TABLE banners ADD CONSTRAINT ck_banners_period
    CHECK (starts_at IS NULL OR ends_at IS NULL OR ends_at > starts_at);
ALTER TABLE banners ADD CONSTRAINT uq_banners_idempotency_key UNIQUE (idempotency_key);
