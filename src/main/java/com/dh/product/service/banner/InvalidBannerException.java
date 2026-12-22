package com.dh.product.service.banner;

/** 배너 입력값 규칙 위반(400). 메시지는 관리 화면에 그대로 보인다. */
public class InvalidBannerException extends RuntimeException {

    public InvalidBannerException(String message) {
        super(message);
    }
}
