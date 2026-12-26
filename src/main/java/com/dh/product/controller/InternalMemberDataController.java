package com.dh.product.controller;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.service.MemberDataPurgeService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * 회원 탈퇴 때 auth.api 가 클러스터 내부망으로만 호출한다 (gateway#446). {@code /internal/**} 은 게이트웨이에
 * 라우트가 없어 외부에서 도달할 수 없다({@link InventoryController} 와 같은 신뢰 경계).
 *
 * <p>회원 식별자가 접근 로그와 추적에 남지 않도록 URL 이 아니라 본문으로 받는다.
 */
@RestController
@RequestMapping("/internal/member-data")
public class InternalMemberDataController {

    private final MemberDataPurgeService memberDataPurgeService;

    public InternalMemberDataController(MemberDataPurgeService memberDataPurgeService) {
        this.memberDataPurgeService = memberDataPurgeService;
    }

    /** {@code userId} 는 Keycloak {@code sub}. */
    public record PurgeRequest(@NotBlank String userId) {
    }

    @PostMapping("/purge")
    public MemberDataPurgeService.PurgeResult purge(@Valid @RequestBody PurgeRequest request) {
        return memberDataPurgeService.purge(request.userId());
    }
}
