-- V31: 상품명·브랜드 부분 일치 검색용 트라이그램 인덱스(gateway#413).
-- 검색은 lower(name) LIKE '%검색어%' 라 B-tree 를 쓰지 못하고 상품 전체를 읽었다.
-- pg_trgm 은 trusted 확장이라 데이터베이스 CREATE 권한만 있으면 superuser 가 아니어도 설치된다.
-- 검색어가 2글자 이하면 온전한 트라이그램이 없어 이 인덱스로 좁혀지지 않는다.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_products_name_trgm
    ON products USING gin (lower(name) gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_products_brand_trgm
    ON products USING gin (lower(brand) gin_trgm_ops);
