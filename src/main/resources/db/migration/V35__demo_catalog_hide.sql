-- 데모 카탈로그를 한 번에 내리고 되돌리기 위한 준비(gateway#447).
--
-- 1) categories 에는 노출 여부를 나타내는 값이 없어 데모 카테고리만 숨길 수 없었다. 기본값이 TRUE 라 지금 보이는
--    카테고리는 그대로 보인다. 숨긴 카테고리도 판매 중(LIVE) 상품이 달리면 다시 보인다(CategoryVisibility).
-- 2) demo_catalog_hidden 은 내리기가 "실제로 내린" 행만 적는 기록이다. 되돌릴 때 이 기록에 있는 것만 올려야
--    원래 숨겨져 있던 항목까지 공개되지 않는다. 상태 변경과 같은 트랜잭션에서 쓴다.
--    내리고 되돌리는 스크립트: 서버의 ~/msa/scripts/toggle-demo-catalog.sh
ALTER TABLE categories ADD COLUMN is_active BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE demo_catalog_hidden (
    entity_type VARCHAR(20) NOT NULL CHECK (entity_type IN ('PRODUCT', 'BANNER', 'CATEGORY')),
    entity_id   BIGINT      NOT NULL,
    hidden_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (entity_type, entity_id)
);
