package com.dh.product.service.review;

/** 구매 확정(DELIVERED) 본인의 주문 항목이 아닐 때 → 403 Forbidden. */
public class ReviewIneligibleException extends RuntimeException {
    private final String reason;

    public ReviewIneligibleException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
