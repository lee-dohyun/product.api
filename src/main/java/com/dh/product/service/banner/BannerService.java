package com.dh.product.service.banner;

import java.util.List;
import java.util.Optional;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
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
 * <p>{@code @CacheEvict(allEntries = true)} 를 쓰지 않는다. Spring Data Redis 의 {@code clear()} 는 삭제가 끝나기
 * 전에 돌아와서, 저장 직후의 조회가 옛 목록을 읽는다. {@code invalidate()} 는 끝날 때까지 기다린다.
 *
 * <p>여기에 {@code @Transactional} 을 붙이지 말 것 - 이유는 {@link BannerStore} 주석 참고.
 */
@Service
@RequiredArgsConstructor
public class BannerService {

    private static final int MAX_KEY = 64;

    private final BannerRepository repository;
    private final BannerStore store;
    private final CacheManager cacheManager;

    /** 생성 결과. {@code created} 가 false 면 같은 키의 요청이 이미 만든 배너다. */
    public record CreateResult(AdminBannerResponse banner, boolean created) {
    }

    public List<AdminBannerResponse> list() {
        return repository.findAllByOrderBySortOrderAscIdAsc().stream().map(BannerService::toResponse).toList();
    }

    public CreateResult create(BannerRequest request, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY) {
            throw new InvalidBannerException("Idempotency-Key 헤더(64자 이하)가 필요합니다.");
        }
        BannerRequest valid = BannerRules.normalize(request);
        Optional<Banner> existing = repository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            // 앞선 요청이 커밋 뒤 캐시를 비우지 못하고 끊겼을 수 있어 재전송에서도 비운다.
            evictMainBanners();
            return new CreateResult(toResponse(existing.get()), false);
        }
        try {
            Banner inserted = store.insert(valid, idempotencyKey);
            evictMainBanners();
            return new CreateResult(toResponse(inserted), true);
        } catch (DataIntegrityViolationException e) {
            // 같은 키의 요청이 동시에 들어와 진 쪽만 여기서 앞선 결과를 돌려준다. 다른 무결성 위반은 숨기지 않는다.
            Banner winner = repository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            evictMainBanners();
            return new CreateResult(toResponse(winner), false);
        }
    }

    public AdminBannerResponse update(Long id, BannerRequest request) {
        Banner updated = store.update(id, BannerRules.normalize(request));
        evictMainBanners();
        return toResponse(updated);
    }

    public void delete(Long id) {
        store.delete(id);
        evictMainBanners();
    }

    private void evictMainBanners() {
        Cache cache = cacheManager.getCache(CacheNames.MAIN_BANNERS);
        if (cache != null) {
            cache.invalidate();
        }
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
