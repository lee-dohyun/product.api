package com.dh.product.service.restock;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.domain.Inventory;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.RestockAlert;
import com.dh.product.domain.RestockAlertStatus;
import com.dh.product.dto.RestockAlertDtos.RestockAlertResponse;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.repository.RestockAlertRepository;

/**
 * 재입고 알림 DB 쓰기 트랜잭션 경계 컴포넌트 (gateway#462).
 *
 * <p>동시 중복 신청({@code DataIntegrityViolationException}) 복구는 반드시 트랜잭션 바깥인
 * {@link RestockAlertService} 에서 처리한다.
 */
@Component
public class RestockAlertStore {

    private final RestockAlertRepository restockAlertRepository;
    private final ProductVariantRepository variantRepository;
    private final InventoryRepository inventoryRepository;

    public RestockAlertStore(
            RestockAlertRepository restockAlertRepository,
            ProductVariantRepository variantRepository,
            InventoryRepository inventoryRepository) {
        this.restockAlertRepository = restockAlertRepository;
        this.variantRepository = variantRepository;
        this.inventoryRepository = inventoryRepository;
    }

    public record SubscribeOutcome(RestockAlertResponse response, boolean created) {
    }

    @Transactional
    public SubscribeOutcome createIfAbsent(String userId, Long variantId) {
        List<ProductVariant> found = variantRepository.findAllByIdWithProduct(List.of(variantId));
        if (found.isEmpty()) {
            throw new NoSuchElementException("상품 옵션을 찾을 수 없습니다: " + variantId);
        }
        ProductVariant variant = found.getFirst();
        Product product = variant.getProduct();
        if (!product.isPubliclyVisible()) {
            throw new NoSuchElementException("상품 옵션을 찾을 수 없습니다: " + variantId);
        }
        if (!variant.isActive()) {
            throw new IllegalStateException("판매 중지된 옵션은 재입고 알림을 신청할 수 없습니다.");
        }

        Optional<RestockAlert> existing = restockAlertRepository
                .findByUserIdAndVariantIdAndStatus(userId, variantId, RestockAlertStatus.ACTIVE);
        if (existing.isPresent()) {
            return new SubscribeOutcome(RestockAlertResponse.from(existing.get()), false);
        }

        Inventory inventory = inventoryRepository.findByVariantId(variantId)
                .orElseThrow(() -> new NoSuchElementException("재고 정보를 찾을 수 없습니다: " + variantId));
        if (inventory.getQuantity() > 0) {
            throw new IllegalStateException("재고가 있는 상품은 재입고 알림을 신청할 수 없습니다.");
        }

        RestockAlert saved = restockAlertRepository.saveAndFlush(
                new RestockAlert(userId, product.getId(), variantId));
        return new SubscribeOutcome(RestockAlertResponse.from(saved), true);
    }

    @Transactional(readOnly = true)
    public Optional<RestockAlertResponse> findActive(String userId, Long variantId) {
        return restockAlertRepository
                .findByUserIdAndVariantIdAndStatus(userId, variantId, RestockAlertStatus.ACTIVE)
                .map(RestockAlertResponse::from);
    }

    @Transactional
    public void cancel(String userId, Long variantId) {
        restockAlertRepository.cancelActive(userId, variantId, Instant.now());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markNotified(Long alertId) {
        restockAlertRepository.markNotifiedIfActive(alertId, Instant.now());
    }
}
