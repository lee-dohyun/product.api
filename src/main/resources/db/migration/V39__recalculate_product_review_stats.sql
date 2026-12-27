-- =========================================================
-- 실제 공개(VISIBLE) 리뷰 기준으로 products.rating_avg / review_count 재집계·백필
-- (product.api#176)
--
-- 배경:
--   V13(product.api#28)이 리뷰 기능 도입 전 데모 상품에 가짜 평점(3.5~5.0)과
--   리뷰 수(5~487)를 채워 넣었다. product.api#177 로 등록·수정 요청에서의
--   수동 주입은 막혔지만, 기존 가짜 값이 남아 9128번 등이 실제 리뷰 0건인데도
--   평점 4.3 / 리뷰 124개로 응답하고 있었다.
--
-- 규칙:
--   - ReviewStore.recalculateProductStats() 와 동일하게 status = 'VISIBLE' 리뷰만 집계한다.
--   - 공개 리뷰가 없는 상품은 rating_avg = NULL, review_count = 0 으로 맞춘다.
--   - rating 은 1~5 양수 정수이므로 PostgreSQL ROUND(AVG(rating)::numeric, 1) 은
--     Java BigDecimal.setScale(1, RoundingMode.HALF_UP) 과 동일하게 반올림된다.
--   - IS DISTINCT FROM 조건으로 이미 일치하는 행은 건드리지 않아 멱등(idempotent)하며
--     불필요한 row version/WAL 증가를 피한다.
--   - V13 의 구식 컬럼 코멘트("관리자 직접 입력")도 서버 소유 집계값 기준으로 갱신한다.
-- =========================================================
WITH agg AS (
    SELECT product_id,
           COUNT(*)::int AS review_count,
           ROUND(AVG(rating)::numeric, 1)::numeric(2,1) AS rating_avg
      FROM product_reviews
     WHERE status = 'VISIBLE'
     GROUP BY product_id
)
UPDATE products p
   SET rating_avg   = a.rating_avg,
       review_count = a.review_count
  FROM (
      SELECT p2.id,
             agg.rating_avg,
             COALESCE(agg.review_count, 0) AS review_count
        FROM products p2
        LEFT JOIN agg ON agg.product_id = p2.id
  ) a
 WHERE p.id = a.id
   AND (
       p.rating_avg   IS DISTINCT FROM a.rating_avg
    OR p.review_count IS DISTINCT FROM a.review_count
   );

COMMENT ON COLUMN products.rating_avg IS
    '공개(VISIBLE) 리뷰 평균 평점(소수 1자리, 리뷰 없음은 NULL) — ReviewStore.recalculateProductStats() 전용 (product.api#176)';
COMMENT ON COLUMN products.review_count IS
    '공개(VISIBLE) 리뷰 건수 — ReviewStore.recalculateProductStats() 전용 (product.api#176)';
