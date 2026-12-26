-- 협력사가 화면에서 직접 가입하며 만든 판매자 (gateway#433).
-- auth.api partner_signup_applications.public_id 와 같은 값이다. 담당자가 대신 등록한 판매자는 NULL.
-- 같은 신청이 다시 와도 판매자가 두 번 생기지 않게 유니크로 막는다.
ALTER TABLE sellers ADD COLUMN signup_application_id UUID NULL;
ALTER TABLE sellers ADD CONSTRAINT uq_sellers_signup_application_id UNIQUE (signup_application_id);
