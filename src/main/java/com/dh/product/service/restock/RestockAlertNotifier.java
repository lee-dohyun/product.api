package com.dh.product.service.restock;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.dh.product.domain.RestockAlert;
import com.dh.product.domain.RestockAlertStatus;
import com.dh.product.repository.RestockAlertRepository;
import com.dh.product.service.AuthApiClient;
import com.dh.product.service.AuthApiClient.NotificationResult;

/**
 * 재입고 커밋 이후 알림 발송 리스너 (gateway#462).
 *
 * <p>{@link TransactionPhase#AFTER_COMMIT} 에서 실행되므로 재고 트랜잭션이 롤백되면 발송되지 않으며,
 * {@link AuthApiClient} 원격 HTTP 호출은 항상 DB 트랜잭션 바깥에서 수행된다.
 */
@Component
public class RestockAlertNotifier {

    private static final Logger log = LoggerFactory.getLogger(RestockAlertNotifier.class);
    private static final int MAX_BODY_LENGTH = 160;

    private final RestockAlertRepository restockAlertRepository;
    private final RestockAlertStore restockAlertStore;
    private final AuthApiClient authApiClient;

    public RestockAlertNotifier(
            RestockAlertRepository restockAlertRepository,
            RestockAlertStore restockAlertStore,
            AuthApiClient authApiClient) {
        this.restockAlertRepository = restockAlertRepository;
        this.restockAlertStore = restockAlertStore;
        this.authApiClient = authApiClient;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onVariantRestocked(VariantRestockedEvent event) {
        List<RestockAlert> alerts = restockAlertRepository
                .findByVariantIdAndStatusOrderByIdAsc(event.variantId(), RestockAlertStatus.ACTIVE);
        if (alerts.isEmpty()) {
            return;
        }
        String label = event.sku() != null && !event.sku().isBlank()
                ? event.productName() + " (" + event.sku() + ")"
                : event.productName();
        String body = truncate(label + " 상품이 재입고되었습니다.", MAX_BODY_LENGTH);
        String linkUrl = "https://product.posselect.com/products/" + event.productId();

        for (RestockAlert alert : alerts) {
            String dedupKey = "restock-alert:" + alert.getPublicId();
            try {
                NotificationResult result = authApiClient.createNotification(
                        alert.getUserId(),
                        "RESTOCK_ALERT",
                        "재입고 알림",
                        body,
                        linkUrl,
                        dedupKey);
                if (result == NotificationResult.CREATED
                        || result == NotificationResult.DUPLICATE
                        || result == NotificationResult.MEMBER_NOT_FOUND) {
                    restockAlertStore.markNotified(alert.getId());
                } else {
                    log.warn("재입고 알림 발송 실패 — ACTIVE 유지: alertId={} variantId={}",
                            alert.getPublicId(), event.variantId());
                }
            } catch (RuntimeException e) {
                log.warn("재입고 알림 처리 중 예외 — ACTIVE 유지: alertId={} variantId={} reason={}",
                        alert.getPublicId(), event.variantId(), e.getMessage());
            }
        }
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
