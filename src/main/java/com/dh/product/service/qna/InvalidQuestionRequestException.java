package com.dh.product.service.qna;

/** 상품 Q&amp;A 요청 검증 실패 (400 Bad Request) (gateway#461). */
public class InvalidQuestionRequestException extends RuntimeException {
    public InvalidQuestionRequestException(String message) {
        super(message);
    }
}
