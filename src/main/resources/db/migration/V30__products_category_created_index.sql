-- V30: 메인 카테고리 영역이 카테고리마다 최신 LIVE 상품 몇 건만 읽게 하는 인덱스(product.api#160).
-- V29 의 (category_id, status, id DESC) 는 정렬 키가 id 라 등록 시각 순 LIMIT 에 쓰이지 못한다.
CREATE INDEX IF NOT EXISTS idx_products_cat_status_created_desc
    ON products (category_id, status, created_at DESC, id DESC);
