package com.dh.product.service.restock;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.RestockAlert;
import com.dh.product.domain.RestockAlertStatus;
import com.dh.product.dto.RestockAlertDtos.ProductRestockSubscriptionsResponse;
import com.dh.product.dto.RestockAlertDtos.RestockAlertSubscriptionResponse;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.repository.RestockAlertRepository;
import com.dh.product.service.restock.RestockAlertStore.SubscribeOutcome;

/**
 * 재입고 알림 비즈니스 로직 (gateway#462).
 *
 * <p><b>이 클래스에는 {@code @Transactional} 을 붙이지 않는다.</b> 동시 중복 신청으로 인한
 * {@code uq_restock_alerts_user_variant_active} 제약 위반을 트랜잭션 바깥에서 잡아
 * 멱등하게 {@code 200 OK} 로 돌려주기 위함이다.
 */
@Service
public class RestockAlertService {

    private static final Logger log = LoggerFactory.getLogger(RestockAlertService.class);

    private final RestockAlertRepository restockAlertRepository;
    private final ProductVariantRepository variantRepository;
    private final RestockAlertStore restockAlertStore;

    public RestockAlertService(
            RestockAlertRepository restockAlertRepository,
            ProductVariantRepository variantRepository,
            RestockAlertStore restockAlertStore) {
        this.restockAlertRepository = restockAlertRepository;
        this.variantRepository = variantRepository;
        this.restockAlertStore = restockAlertStore;
    }

    public SubscribeOutcome subscribe(String userId, Long variantId) {
        try {
            return restockAlertStore.createIfAbsent(userId, variantId);
        } catch (DataIntegrityViolationException e) {
            String cause = String.valueOf(e.getMostSpecificCause().getMessage());
            if (!cause.contains("uq_restock_alerts_user_variant_active")) {
                throw e;
            }
            log.info("동시 재입고 알림 중복 신청 차단 — 기존 신청 반환: variantId={}", variantId);
            return restockAlertStore.findActive(userId, variantId)
                    .map(existing -> new SubscribeOutcome(existing, false))
                    .orElseThrow(() -> e);
        }
    }

    public void cancel(String userId, Long variantId) {
        restockAlertStore.cancel(userId, variantId);
    }

    public ProductRestockSubscriptionsResponse getProductSubscriptions(Long productId, String userId) {
        if (userId == null || userId.isBlank()) {
            return new ProductRestockSubscriptionsResponse(List.of());
        }
        List<Long> variantIds = restockAlertRepository
                .findByUserIdAndProductIdAndStatus(userId, productId, RestockAlertStatus.ACTIVE)
                .stream()
                .map(RestockAlert::getVariantId)
                .toList();
        return new ProductRestockSubscriptionsResponse(variantIds);
    }

    public List<RestockAlertSubscriptionResponse> listMine(String userId) {
        List<RestockAlert> alerts = restockAlertRepository
                .findByUserIdAndStatusOrderByCreatedAtDescIdDesc(userId, RestockAlertStatus.ACTIVE);
        if (alerts.isEmpty()) {
            return List.of();
        }
        List<Long> variantIds = alerts.stream().map(RestockAlert::getVariantId).distinct().toList();
        Map<Long, ProductVariant> variants = variantRepository.findAllByIdWithProduct(variantIds).stream()
                .collect(Collectors.toMap(ProductVariant::getId, Function.identity()));
        return alerts.stream().map(alert -> {
            ProductVariant v = variants.get(alert.getVariantId());
            String productName = v != null ? v.getProduct().getName() : "";
            String sku = v != null ? v.getSku() : null;
            return new RestockAlertSubscriptionResponse(
                    alert.getPublicId(),
                    alert.getProductId(),
                    productName,
                    alert.getVariantId(),
                    sku,
                    alert.getStatus().name(),
                    alert.getCreatedAt());
        }).toList();
    }
}
