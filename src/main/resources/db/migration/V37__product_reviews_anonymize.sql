-- 회원 탈퇴 때 리뷰는 별점·내용만 남기고 작성자 이름과 회원 연결(user_id)을 지운다(gateway#446).
-- user_id 가 NULL 이면 탈퇴한 회원의 리뷰다. 작성 경로는 여전히 user_id 를 반드시 넣는다.
ALTER TABLE product_reviews ALTER COLUMN user_id DROP NOT NULL;
