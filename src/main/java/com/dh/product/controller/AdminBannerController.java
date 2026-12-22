package com.dh.product.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.dto.BannerDtos.AdminBannerResponse;
import com.dh.product.dto.BannerDtos.BannerRequest;
import com.dh.product.service.banner.BannerService;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

/**
 * 메인 배너 관리 API (gateway#415).
 *
 * <p>{@link AdminAuthInterceptor} 가 조회까지 {@code PRODUCT_MANAGER} / {@code SYSTEM_ADMIN} 역할을 검증한다.
 * 고객이 보는 목록은 {@code GET /api/products/main/banners} 다.
 */
@RestController
@RequestMapping("/api/admin/banners")
@RequiredArgsConstructor
public class AdminBannerController {

    private static final String TARGET = "BANNER";

    private final BannerService bannerService;
    private final AdminAuditLogger auditLogger;

    @GetMapping
    public List<AdminBannerResponse> list() {
        return bannerService.list();
    }

    @PostMapping
    public ResponseEntity<AdminBannerResponse> create(
            @RequestBody BannerRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest) {
        BannerService.CreateResult result = bannerService.create(request, idempotencyKey);
        if (!result.created()) {
            return ResponseEntity.ok(result.banner());
        }
        audit(httpRequest, "BANNER_CREATE", result.banner().id(), summary(result.banner()));
        return ResponseEntity.status(HttpStatus.CREATED).body(result.banner());
    }

    @PutMapping("/{id}")
    public AdminBannerResponse update(
            @PathVariable Long id, @RequestBody BannerRequest request, HttpServletRequest httpRequest) {
        AdminBannerResponse updated = bannerService.update(id, request);
        audit(httpRequest, "BANNER_UPDATE", id, summary(updated));
        return updated;
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest httpRequest) {
        bannerService.delete(id);
        audit(httpRequest, "BANNER_DELETE", id, null);
        return ResponseEntity.noContent().build();
    }

    private void audit(HttpServletRequest request, String action, Long id, String summary) {
        AdminPrincipal admin = (AdminPrincipal) request.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        auditLogger.record(admin, action, TARGET, String.valueOf(id), summary);
    }

    private static String summary(AdminBannerResponse b) {
        return "title=" + b.title() + ", active=" + b.active() + ", sortOrder=" + b.sortOrder()
                + ", startsAt=" + b.startsAt() + ", endsAt=" + b.endsAt();
    }
}
