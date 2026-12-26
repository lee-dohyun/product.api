package com.dh.product.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;

import com.dh.product.config.CacheNames;

import com.dh.product.dto.InventoryDtos.DeductItem;
import com.dh.product.dto.InventoryDtos.InventoryBalanceResponse;

/**
 * 주문 결제 확정 시 order.api가 호출하는 재고 차감의 진입점 (Redmine posselect #211).
 *
 * <p>order.api는 자기 트랜잭션 안에서 5초 타임아웃으로 이 API를 호출한다. 차감이 여기서 커밋된
 * 뒤 응답만 유실되면 order.api는 롤백해 주문을 CREATED로 되돌리고, 사용자가 결제를 재시도하면
 * 같은 주문으로 재고가 두 번 빠지던 것이 #211이다. 방어는 두 겹이다 — 응용 레벨의 이력 확인
 * ({@link InventoryDeductor#deductOnce})과 DB 레벨의 부분 유니크 인덱스(V3).
 */
@Service
public class InventoryDeductionService {

    private static final Logger log = LoggerFactory.getLogger(InventoryDeductionService.class);

    private final InventoryDeductor deductor;

    public InventoryDeductionService(InventoryDeductor deductor) {
        this.deductor = deductor;
    }

    /**
     * <b>이 메서드에는 {@code @Transactional}을 붙이지 말 것 — 이 클래스에 클래스 레벨 선언이
     * 없는 것도 의도적이다.</b> 아래 catch는 실패한 트랜잭션 <i>바깥</i>이어야 의미가 있다.
     * 트랜잭션 안에서 잡으면 이미 rollback-only로 표시된 뒤라 이어지는 잔고 조회까지 같이 죽는다.
     * 트랜잭션 경계는 {@link InventoryDeductor}에만 있다.
     */
    @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }, allEntries = true)
    public List<InventoryBalanceResponse> deductForOrder(Long orderId, List<DeductItem> items) {
        try {
            return deductor.deductOnce(orderId, items);
        } catch (DataIntegrityViolationException e) {
            // 같은 주문의 차감이 동시에 두 번 들어와 유니크 인덱스가 뒤엣것을 막은 경우만 성공으로 취급한다.
            // 앞엣것의 차감이 실제로 커밋돼 있는지까지 본다 - 확인 없이 성공으로 바꾸면 재고가 안 빠진 채 결제된다(#175).
            if (!violates(e, "uq_inventory_transactions_order_active_deduct") || !deductor.hasActiveDeduct(orderId)) {
                throw e;
            }
            log.info("동시 중복 차감 요청을 유니크 제약으로 차단 (orderId={})", orderId);
            return deductor.currentBalances(items);
        }
    }

    /** 교환 발송분 차감(gateway#320). 같은 클레임의 동시 재시도가 V25 유니크 인덱스에 걸리면 성공으로 돌려준다. */
    @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }, allEntries = true)
    public List<InventoryBalanceResponse> deductForClaim(Long orderId, String claimKey, List<DeductItem> items) {
        try {
            return deductor.deductForClaimOnce(orderId, claimKey, items);
        } catch (DataIntegrityViolationException e) {
            if (!isClaimKeyDuplicate(e)) {
                // 다른 제약 위반(예: 운영에만 있던 유형 CHECK)을 "이미 처리됨"으로 바꾸면 차감이 안 됐는데 성공이 나간다
                // — 2026-10-14 운영에서 실제로 그랬다. 클레임 키 유니크 충돌만 중복 요청으로 본다.
                throw e;
            }
            log.info("동시 중복 교환 차감 요청을 유니크 제약으로 차단 (orderId={}, claimKey={})", orderId, claimKey);
            return deductor.currentBalances(items);
        }
    }

    /** 상품별 부분 복원(gateway#320). 같은 클레임의 동시 재시도가 V25 유니크 인덱스에 걸리면 성공으로 돌려준다. */
    @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }, allEntries = true)
    public List<InventoryBalanceResponse> restorePartial(Long orderId, String claimKey,
            List<com.dh.product.dto.InventoryDtos.PartialRestoreItem> items) {
        try {
            return deductor.restorePartialOnce(orderId, claimKey, items);
        } catch (DataIntegrityViolationException e) {
            if (!isClaimKeyDuplicate(e)) {
                throw e;
            }
            log.info("동시 중복 부분 복원 요청을 유니크 제약으로 차단 (orderId={}, claimKey={})", orderId, claimKey);
            return deductor.currentBalancesForRestore(items.stream()
                    .map(i -> new com.dh.product.dto.InventoryDtos.RestoreItem(i.variantId(), i.quantity()))
                    .toList());
        }
    }

    @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }, allEntries = true)
    public List<InventoryBalanceResponse> restoreForOrder(Long orderId, List<com.dh.product.dto.InventoryDtos.RestoreItem> items) {
        try {
            return deductor.restoreOnce(orderId, items);
        } catch (DataIntegrityViolationException e) {
            log.info("동시 중복 복원 요청을 유니크 제약으로 차단 (orderId={})", orderId);
            return deductor.currentBalancesForRestore(items);
        }
    }

    /** V25 의 (claim_key, inventory_id) 유니크 인덱스 충돌인가 — 같은 클레임의 동시 재시도만 이걸로 막힌다. */
    static boolean isClaimKeyDuplicate(DataIntegrityViolationException e) {
        return violates(e, "uq_inventory_transactions_claim_restore");
    }

    private static boolean violates(DataIntegrityViolationException e, String constraint) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(constraint)) {
                return true;
            }
        }
        return false;
    }
}
