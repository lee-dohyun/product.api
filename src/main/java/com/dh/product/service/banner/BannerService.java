package com.dh.product.service.banner;

import java.util.List;
import java.util.Optional;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import com.dh.product.config.CacheNames;
import com.dh.product.domain.Banner;
import com.dh.product.dto.BannerDtos.AdminBannerResponse;
import com.dh.product.dto.BannerDtos.BannerRequest;
import com.dh.product.repository.BannerRepository;

import lombok.RequiredArgsConstructor;

/**
 * 메인 배너 관리 (gateway#415). 쓰기는 전부 {@code main-banners} 캐시를 비운다.
 *
 * <p>여기에 {@code @Transactional} 을 붙이지 말 것 - 이유는 {@link BannerStore} 주석 참고.
 */
@Service
@RequiredArgsConstructor
public class BannerService {

    private static final int MAX_KEY = 64;

    private final BannerRepository repository;
    private final BannerStore store;

    /** 생성 결과. {@code created} 가 false 면 같은 키의 요청이 이미 만든 배너다. */
    public record CreateResult(AdminBannerResponse banner, boolean created) {
    }

    public List<AdminBannerResponse> list() {
        return repository.findAllByOrderBySortOrderAscIdAsc().stream().map(BannerService::toResponse).toList();
    }

    @CacheEvict(cacheNames = CacheNames.MAIN_BANNERS, allEntries = true)
    public CreateResult create(BannerRequest request, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY) {
            throw new InvalidBannerException("Idempotency-Key 헤더(64자 이하)가 필요합니다.");
        }
        BannerRequest valid = BannerRules.normalize(request);
        Optional<Banner> existing = repository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return new CreateResult(toResponse(existing.get()), false);
        }
        try {
            return new CreateResult(toResponse(store.insert(valid, idempotencyKey)), true);
        } catch (DataIntegrityViolationException e) {
            // 같은 키의 요청이 동시에 들어와 진 쪽만 여기서 앞선 결과를 돌려준다. 다른 무결성 위반은 숨기지 않는다.
            Banner winner = repository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            return new CreateResult(toResponse(winner), false);
        }
    }

    @CacheEvict(cacheNames = CacheNames.MAIN_BANNERS, allEntries = true)
    public AdminBannerResponse update(Long id, BannerRequest request) {
        return toResponse(store.update(id, BannerRules.normalize(request)));
    }

    @CacheEvict(cacheNames = CacheNames.MAIN_BANNERS, allEntries = true)
    public void delete(Long id) {
        store.delete(id);
    }

    private static AdminBannerResponse toResponse(Banner b) {
        return new AdminBannerResponse(
                b.getId(),
                b.getTitle(),
                b.getSubtitle(),
                b.getImageUrl(),
                b.getLink(),
                b.getBgColor(),
                b.getSortOrder() == null ? 0 : b.getSortOrder(),
                Boolean.TRUE.equals(b.getIsActive()),
                b.getStartsAt(),
                b.getEndsAt());
    }
}
