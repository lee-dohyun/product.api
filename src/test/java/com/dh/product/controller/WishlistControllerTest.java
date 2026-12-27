package com.dh.product.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import java.math.BigDecimal;
import java.util.List;

import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.cache.test.autoconfigure.AutoConfigureCache;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.dh.product.dto.WishlistResponse;
import com.dh.product.service.WishlistService;

// Boot 4 부터 @WebMvcTest 가 캐시 자동 설정을 끌어오지 않는다 - Application 의 @EnableCaching 이
// CacheManager 를 요구하므로 테스트용(no-op) 캐시를 명시한다(gateway#348).
@AutoConfigureCache
@WebMvcTest(WishlistController.class)
class WishlistControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WishlistService wishlistService;

    @MockitoBean
    private com.dh.product.service.GuestWishlistStore guestStore;

    @MockitoBean
    private com.dh.product.service.GuestWishlistMerger merger;
    
    @MockitoBean
    private com.dh.product.config.AdminJwtVerifier adminJwtVerifier;

    // PartnerAuthInterceptor(product.api#75)도 @WebMvcTest 슬라이스에 올라온다 - 의존 빈이 없으면 컨텍스트가 안 뜬다.
    @MockitoBean
    private com.dh.product.config.PartnerJwtVerifier partnerJwtVerifier;

    @MockitoBean
    private com.dh.product.repository.SellerRepository sellerRepository;

    @Test
    @DisplayName("찜 추가 API")
    void addWishlist() throws Exception {
        String userId = "user-1";
        Long productId = 100L;
        given(wishlistService.addWishlist(userId, productId)).willReturn(1L);

        mockMvc.perform(post("/api/wishlists")
                .header("X-User-Id", userId)
                .param("productId", productId.toString())
                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value(1L));
    }

    @Test
    @DisplayName("찜 목록 조회 API")
    void getWishlists() throws Exception {
        String userId = "user-1";
        WishlistResponse resp = new WishlistResponse(
                1L, 100L, "Product A", BigDecimal.valueOf(15000), BigDecimal.valueOf(20000),
                "https://image.posselect.com/a.png", 5, true);

        given(wishlistService.getWishlistResponses(eq(userId), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(resp)));

        mockMvc.perform(get("/api/wishlists")
                .header("X-User-Id", userId)
                .param("page", "0")
                .param("size", "10")
                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(1L))
                .andExpect(jsonPath("$.content[0].productId").value(100L))
                .andExpect(jsonPath("$.content[0].productName").value("Product A"))
                .andExpect(jsonPath("$.content[0].price").value(15000))
                .andExpect(jsonPath("$.content[0].listPrice").value(20000))
                .andExpect(jsonPath("$.content[0].thumbnailUrl").value("https://image.posselect.com/a.png"))
                .andExpect(jsonPath("$.content[0].stockQuantity").value(5))
                .andExpect(jsonPath("$.content[0].available").value(true))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    @DisplayName("찜 목록 size 는 1..100 으로, page 는 0 이상으로 클램핑된다 (product.api#177)")
    void getWishlistsClampsPageAndSize() throws Exception {
        String userId = "user-1";
        given(wishlistService.getWishlistResponses(eq(userId), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of()));

        mockMvc.perform(get("/api/wishlists")
                .header("X-User-Id", userId)
                .param("page", "-3")
                .param("size", "500"))
                .andExpect(status().isOk());

        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        org.mockito.Mockito.verify(wishlistService).getWishlistResponses(eq(userId), captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().getPageNumber()).isZero();
        org.assertj.core.api.Assertions.assertThat(captor.getValue().getPageSize()).isEqualTo(100);

        mockMvc.perform(get("/api/wishlists")
                .header("X-User-Id", userId)
                .param("size", "0"))
                .andExpect(status().isOk());

        org.mockito.Mockito.verify(wishlistService, org.mockito.Mockito.times(2))
                .getWishlistResponses(eq(userId), captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().getPageSize()).isEqualTo(1);
    }

    @Test
    @DisplayName("찜한 상품 ID 조회 API - 페이지 없이 전체 ID 를 배열로 돌려준다")
    void getWishlistProductIds() throws Exception {
        String userId = "user-1";
        given(wishlistService.getWishlistProductIds(userId)).willReturn(List.of(100L, 200L));

        mockMvc.perform(get("/api/wishlists/product-ids").header("X-User-Id", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0]").value(100L))
                .andExpect(jsonPath("$[1]").value(200L));
    }

    @Test
    @DisplayName("찜 취소 API")
    void removeWishlist() throws Exception {
        String userId = "user-1";
        Long productId = 100L;

        mockMvc.perform(delete("/api/wishlists/{productId}", productId)
                .header("X-User-Id", userId)
                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
    }
}
