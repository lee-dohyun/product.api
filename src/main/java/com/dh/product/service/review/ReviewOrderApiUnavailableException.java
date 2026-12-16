package com.dh.product.service.review;

/** order.api 내부 구매 자격 확인 API 호출이 실패했을 때 → 503 Service Unavailable. */
public class ReviewOrderApiUnavailableException extends RuntimeException {
    public ReviewOrderApiUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
