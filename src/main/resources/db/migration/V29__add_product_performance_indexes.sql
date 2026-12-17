-- ============================================================================
-- V29: 부하 테스트(lee-dohyun/gateway#336) 후속 catalogdb 누락 인덱스 추가
--
-- 배경:
--   1. 운영 DB는 Flyway 도입 전 ddl-auto:update로 생성되어 V1__baseline.sql이
--      baseline-on-migrate로 건너뛰어졌고, product_images(product_id) 및
--      inventory_transactions(inventory_id) 인덱스가 운영에 누락돼 있었다.
--   2. 대규모 데이터(상품 30k / 이미지 90k) EXPLAIN ANALYZE 실측에서
--      product_images 20건 배치 조회가 Seq Scan(15.53ms) → Index Scan(0.45ms, 34x)로
--      단축됨을 확인했다.
--   3. 공개 상품 목록(status + id DESC) 및 카테고리 필터 목록(category_id + status + id DESC)
--      복합 인덱스를 추가해 깊은 페이지·희소 상태 조회 성능을 확보한다.
-- ============================================================================

CREATE INDEX IF NOT EXISTS idx_product_images_product_id
    ON product_images (product_id, sort_order);

CREATE INDEX IF NOT EXISTS idx_products_status_id_desc
    ON products (status, id DESC);

CREATE INDEX IF NOT EXISTS idx_products_cat_status_id_desc
    ON products (category_id, status, id DESC);

CREATE INDEX IF NOT EXISTS idx_inventory_transactions_inventory_id
    ON inventory_transactions (inventory_id);
