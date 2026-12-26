package com.dh.product.service.restock;

/**
 * variant 재고가 {@code 0 -> >0} 으로 전환되었을 때 발행되는 내부 이벤트 (gateway#462).
 *
 * <p>트랜잭션 커밋 이후 {@link RestockAlertNotifier} 가 수신하여 원격 알림을 발송한다.
 * 지연 로딩 프록시가 트랜잭션 바깥으로 새지 않도록 스칼라 값만 담는다.
 */
public record VariantRestockedEvent(
        Long productId,
        Long variantId,
        String productName,
        String sku) {
}
