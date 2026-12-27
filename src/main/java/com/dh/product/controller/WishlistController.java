package com.dh.product.controller;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.dto.WishlistResponse;
import com.dh.product.service.GuestWishlistMerger;
import com.dh.product.service.GuestWishlistStore;
import com.dh.product.service.WishlistService;

/**
 * 찜 API. 로그인했으면 계정 찜, 아니면 {@code WISHLIST_ID} 쿠키의 비회원 찜을 쓴다(gateway#479).
 *
 * <p>로그인한 요청에 비회원 쿠키가 함께 오면 그 자리에서 계정으로 옮기고 쿠키를 만료시킨다. 쿠키가
 * {@code .posselect.com} 전체에 실리므로 로그인 뒤 어느 화면에 먼저 도착해도 합쳐진다.
 *
 * @author lee-dohyun
 * @since 2026-12-27
 * @see <a href="https://github.com/lee-dohyun/gateway/issues/479">gateway#479</a>
 */
@RestController
@RequestMapping("/api/wishlists")
public class WishlistController {

    static final int MAX_PAGE_SIZE = 100;
    private static final String USER_ID_HEADER = "X-User-Id";
    private static final String GUEST_COOKIE = "WISHLIST_ID";
    /** 로그인한 브라우저라는 표시(auth.api, gateway#445). 신원 증명이 아니라 토큰 만료를 알아보는 용도로만 쓴다. */
    private static final String LOGIN_SESSION_COOKIE = "LOGIN_SESSION";

    private final WishlistService wishlistService;
    private final GuestWishlistStore guestStore;
    private final GuestWishlistMerger merger;
    private final String cookieDomain;

    public WishlistController(
            WishlistService wishlistService,
            GuestWishlistStore guestStore,
            GuestWishlistMerger merger,
            @Value("${wishlist.guest-cookie-domain:}") String cookieDomain) {
        this.wishlistService = wishlistService;
        this.guestStore = guestStore;
        this.merger = merger;
        this.cookieDomain = cookieDomain;
    }

    @PostMapping
    public ResponseEntity<Long> addWishlist(
            @RequestHeader(name = USER_ID_HEADER, required = false) String userId,
            @CookieValue(name = GUEST_COOKIE, required = false) String guestId,
            @CookieValue(name = LOGIN_SESSION_COOKIE, required = false) String loginSession,
            @RequestParam Long productId) {
        if (isLoggedIn(userId)) {
            return asMember(userId, guestId, () -> wishlistService.addWishlist(userId, productId));
        }
        if (isExpiredLogin(loginSession)) {
            return unauthorized();
        }
        String id = GuestWishlistStore.isGuestId(guestId) ? guestId : UUID.randomUUID().toString();
        wishlistService.addGuestWishlist(id, productId);
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, guestCookie(id)).build();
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
            @RequestHeader(name = USER_ID_HEADER, required = false) String userId,
            @CookieValue(name = GUEST_COOKIE, required = false) String guestId,
            @CookieValue(name = LOGIN_SESSION_COOKIE, required = false) String loginSession,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        PageRequest pageRequest = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));
        if (isLoggedIn(userId)) {
            return asMember(userId, guestId, () -> wishlistService.getWishlistResponses(userId, pageRequest));
        }
        if (isExpiredLogin(loginSession)) {
            return unauthorized();
        }
        return ResponseEntity.ok(GuestWishlistStore.isGuestId(guestId)
                ? wishlistService.getGuestWishlistResponses(guestId, pageRequest)
                : Page.empty(pageRequest));
    }

    @GetMapping("/product-ids")
    public ResponseEntity<List<Long>> getWishlistProductIds(
            @RequestHeader(name = USER_ID_HEADER, required = false) String userId,
            @CookieValue(name = GUEST_COOKIE, required = false) String guestId,
            @CookieValue(name = LOGIN_SESSION_COOKIE, required = false) String loginSession) {
        if (isLoggedIn(userId)) {
            return asMember(userId, guestId, () -> wishlistService.getWishlistProductIds(userId));
        }
        if (isExpiredLogin(loginSession)) {
            return unauthorized();
        }
        return ResponseEntity.ok(GuestWishlistStore.isGuestId(guestId) ? guestStore.productIds(guestId) : List.of());
    }

    @DeleteMapping("/{productId}")
    public ResponseEntity<Void> removeWishlist(
            @RequestHeader(name = USER_ID_HEADER, required = false) String userId,
            @CookieValue(name = GUEST_COOKIE, required = false) String guestId,
            @CookieValue(name = LOGIN_SESSION_COOKIE, required = false) String loginSession,
            @PathVariable Long productId) {
        if (isLoggedIn(userId)) {
            return asMember(userId, guestId, () -> {
                wishlistService.removeWishlist(userId, productId);
                return null;
            });
        }
        if (isExpiredLogin(loginSession)) {
            return unauthorized();
        }
        if (!GuestWishlistStore.isGuestId(guestId)) {
            return ResponseEntity.ok().build();
        }
        guestStore.remove(guestId, productId);
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, guestCookie(guestId)).build();
    }

    /** 비회원 찜을 먼저 옮긴 뒤 요청을 처리한다. 해제 요청이 병합보다 먼저 끝나면 해제한 상품이 되살아난다. */
    private <T> ResponseEntity<T> asMember(String userId, String guestId, Supplier<T> action) {
        boolean discardCookie = guestId != null
                && (!GuestWishlistStore.isGuestId(guestId) || merger.merge(guestId, userId));
        T body = action.get();
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (discardCookie) {
            response.header(HttpHeaders.SET_COOKIE, cookie("", 0));
        }
        return response.body(body);
    }

    private static boolean isLoggedIn(String userId) {
        return userId != null && !userId.isBlank();
    }

    /**
     * 로그인 유지 중인데 액세스 토큰만 만료돼 게이트웨이가 신원 없이 넘긴 요청. 비회원으로 처리하면 하트가
     * 전부 비어 보이고 찜 해제가 계정에 반영되지 않으므로 401 로 알린다.
     */
    private static boolean isExpiredLogin(String loginSession) {
        return "1".equals(loginSession);
    }

    private static <T> ResponseEntity<T> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    private String guestCookie(String id) {
        return cookie(id, GuestWishlistStore.TTL.toSeconds());
    }

    private String cookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(GUEST_COOKIE, value)
                .domain(cookieDomain)
                .httpOnly(true)
                .secure(true)
                .path("/")
                .maxAge(maxAgeSeconds)
                .sameSite("Lax")
                .build()
                .toString();
    }
}
