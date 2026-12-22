package com.dh.product.service.banner;

import java.util.NoSuchElementException;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.domain.Banner;
import com.dh.product.dto.BannerDtos.BannerRequest;
import com.dh.product.repository.BannerRepository;

import lombok.RequiredArgsConstructor;

/**
 * 배너 쓰기의 트랜잭션 경계 (gateway#415).
 *
 * <p>{@link BannerService} 와 나눈 이유는 순서다. 캐시 무효화는 커밋 <b>뒤</b>에 일어나야 하고(커밋 전에 비우면
 * 동시 조회가 옛 행을 다시 캐시에 올린다), 중복 키 위반은 트랜잭션 <b>밖</b>에서 잡아야 뒤이은 조회가 죽지 않는다.
 */
@Component
@RequiredArgsConstructor
class BannerStore {

    private final BannerRepository repository;

    @Transactional
    public Banner insert(BannerRequest r, String idempotencyKey) {
        return repository.saveAndFlush(Banner.builder()
                .title(r.title())
                .subtitle(r.subtitle())
                .imageUrl(r.imageUrl())
                .link(r.link())
                .bgColor(r.bgColor())
                .sortOrder(r.sortOrder())
                .isActive(r.active())
                .startsAt(r.startsAt())
                .endsAt(r.endsAt())
                .idempotencyKey(idempotencyKey)
                .build());
    }

    @Transactional
    public Banner update(Long id, BannerRequest r) {
        Banner banner = find(id);
        banner.update(r.title(), r.subtitle(), r.imageUrl(), r.link(), r.bgColor(), r.sortOrder(),
                r.active(), r.startsAt(), r.endsAt());
        return banner;
    }

    @Transactional
    public void delete(Long id) {
        repository.delete(find(id));
    }

    private Banner find(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("배너를 찾을 수 없습니다: " + id));
    }
}
