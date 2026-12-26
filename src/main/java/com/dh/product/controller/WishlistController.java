package com.dh.product.controller;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.dto.WishlistResponse;
import com.dh.product.service.WishlistService;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/wishlists")
@RequiredArgsConstructor
public class WishlistController {

    static final int MAX_PAGE_SIZE = 100;

    private final WishlistService wishlistService;

    @PostMapping
    public ResponseEntity<Long> addWishlist(
            @RequestHeader("X-User-Id") String userId,
            @RequestParam Long productId) {
        return ResponseEntity.ok(wishlistService.addWishlist(userId, productId));
    }

    /**
     * 찜 목록을 페이지 범위 클램핑({@code page >= 0}, {@code size 1..100}) 및 배치 보강해 반환한다(product.api#177).
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @GetMapping
    public ResponseEntity<Page<WishlistResponse>> getWishlists(
            @RequestHeader("X-User-Id") String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        PageRequest pageRequest = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));
        return ResponseEntity.ok(wishlistService.getWishlistResponses(userId, pageRequest));
    }

    @GetMapping("/product-ids")
    public ResponseEntity<List<Long>> getWishlistProductIds(@RequestHeader("X-User-Id") String userId) {
        return ResponseEntity.ok(wishlistService.getWishlistProductIds(userId));
    }

    @DeleteMapping("/{productId}")
    public ResponseEntity<Void> removeWishlist(
            @RequestHeader("X-User-Id") String userId,
            @PathVariable Long productId) {
        wishlistService.removeWishlist(userId, productId);
        return ResponseEntity.ok().build();
    }
}
