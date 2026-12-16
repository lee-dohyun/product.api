package com.dh.product.service.review;

/** 리뷰 요청 파라미터(별점 범위, 내용 공백 등)가 잘못됐을 때 → 400 Bad Request. */
public class InvalidReviewRequestException extends RuntimeException {
    public InvalidReviewRequestException(String message) {
        super(message);
    }
}
