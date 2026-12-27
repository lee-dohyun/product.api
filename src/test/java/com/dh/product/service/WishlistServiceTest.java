package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.dh.product.domain.Inventory;
import com.dh.product.domain.Offer;
import com.dh.product.domain.OfferStatus;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.Seller;
import com.dh.product.domain.WishlistItem;
import com.dh.product.dto.WishlistResponse;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.repository.WishlistRepository;
import com.dh.product.service.offer.OfferService;

@ExtendWith(MockitoExtension.class)
class WishlistServiceTest {

    @Mock
    private WishlistRepository wishlistRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private ProductVariantRepository productVariantRepository;

    @Mock
    private InventoryRepository inventoryRepository;

    @Mock
    private OfferService offerService;

    @Mock
    private GuestWishlistStore guestStore;

    @InjectMocks
    private WishlistService wishlistService;

    @Test
    @DisplayName("찜 추가 시 정상적으로 저장된다")
    void addWishlist_Success() {
        // given
        String userId = "user-123";
        Long productId = 1L;
        Product product = new Product();
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", productId);
        product.setName("Test Product");
        product.setStatus(ProductStatus.LIVE);

        given(productRepository.findById(productId)).willReturn(Optional.of(product));
        given(wishlistRepository.existsByUserIdAndProductId(userId, productId)).willReturn(false);

        WishlistItem savedItem = new WishlistItem(userId, product);
        org.springframework.test.util.ReflectionTestUtils.setField(savedItem, "id", 100L);
        given(wishlistRepository.save(any(WishlistItem.class))).willReturn(savedItem);

        // when
        Long id = wishlistService.addWishlist(userId, productId);

        // then
        assertThat(id).isEqualTo(100L);
        verify(wishlistRepository).save(any(WishlistItem.class));
    }

    @Test
    @DisplayName("LIVE 가 아닌 상품은 없는 상품과 똑같이 거부된다 (product.api#74)")
    void addWishlist_NonLiveProductIsNotFound() {
        Product draft = new Product();
        draft.setStatus(ProductStatus.DRAFT);
        given(productRepository.findById(5L)).willReturn(Optional.of(draft));

        assertThatThrownBy(() -> wishlistService.addWishlist("user-123", 5L))
                .isInstanceOf(IllegalArgumentException.class);
        verify(wishlistRepository, never()).save(any(WishlistItem.class));
    }

    @Test
    @DisplayName("존재하지 않는 상품을 찜하려고 하면 예외가 발생한다")
    void addWishlist_ProductNotFound() {
        // given
        given(productRepository.findById(999L)).willReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> wishlistService.addWishlist("user-123", 999L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Product not found");
        
        verify(wishlistRepository, never()).save(any());
    }

    @Test
    @DisplayName("이미 찜한 상품을 다시 찜하려고 하면 예외가 발생한다")
    void addWishlist_AlreadyExists() {
        // given
        String userId = "user-123";
        Long productId = 1L;
        given(wishlistRepository.existsByUserIdAndProductId(userId, productId)).willReturn(true);

        // when & then
        assertThatThrownBy(() -> wishlistService.addWishlist(userId, productId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Already added to wishlist");
        
        verify(wishlistRepository, never()).save(any());
    }

    @Test
    @DisplayName("사용자의 찜 목록을 조회한다")
    void getWishlists() {
        // given
        String userId = "user-123";
        Product product = new Product();
        product.setName("Test");
        WishlistItem item = new WishlistItem(userId, product);
        PageRequest pageRequest = PageRequest.of(0, 10);
        given(wishlistRepository.findByUserId(userId, pageRequest)).willReturn(new PageImpl<>(List.of(item)));

        // when
        Page<WishlistItem> results = wishlistService.getWishlists(userId, pageRequest);

        // then
        assertThat(results.getContent()).hasSize(1);
        assertThat(results.getContent().get(0).getUserId()).isEqualTo(userId);
    }

    @Test
    @DisplayName("찜 항목을 삭제한다")
    void removeWishlist() {
        // given
        String userId = "user-123";
        Long productId = 1L;
        WishlistItem item = new WishlistItem(userId, new Product());
        given(wishlistRepository.findByUserIdAndProductId(userId, productId)).willReturn(Optional.of(item));

        // when
        wishlistService.removeWishlist(userId, productId);

        // then
        verify(wishlistRepository).delete(item);
    }

    @Test
    @DisplayName("찜한 상품 ID 는 그 사용자의 것만 조회한다")
    void getWishlistProductIds() {
        given(wishlistRepository.findProductIdsByUserId("user-123")).willReturn(List.of(3L, 1L));

        assertThat(wishlistService.getWishlistProductIds("user-123")).containsExactly(3L, 1L);
    }

    @Test
    @DisplayName("찜 응답은 배치 조회로 가격·정가·재고·노출 여부를 보강하고 PAUSED/품절은 available=false 로 표시한다 (product.api#177)")
    void getWishlistResponses_EnrichesBatchAndMarksUnavailable() {
        Seller seller = new Seller();
        org.springframework.test.util.ReflectionTestUtils.setField(seller, "id", 1L);

        Product live = new Product();
        org.springframework.test.util.ReflectionTestUtils.setField(live, "id", 1L);
        live.setName("정상 상품");
        live.setListPrice(BigDecimal.valueOf(20000));
        live.setStatus(ProductStatus.LIVE);
        live.setSeller(seller);

        Product paused = new Product();
        org.springframework.test.util.ReflectionTestUtils.setField(paused, "id", 2L);
        paused.setName("판매중지 상품");
        paused.setStatus(ProductStatus.PAUSED);
        paused.setSeller(seller);

        ProductVariant v1 = new ProductVariant(live, "V1", BigDecimal.valueOf(18000));
        org.springframework.test.util.ReflectionTestUtils.setField(v1, "id", 11L);
        ProductVariant v2 = new ProductVariant(paused, "V2", BigDecimal.valueOf(10000));
        org.springframework.test.util.ReflectionTestUtils.setField(v2, "id", 22L);
        Offer offer1 = new Offer(seller, v1, BigDecimal.valueOf(15000), OfferStatus.ACTIVE);

        WishlistItem w1 = new WishlistItem("user-123", live);
        org.springframework.test.util.ReflectionTestUtils.setField(w1, "id", 101L);
        WishlistItem w2 = new WishlistItem("user-123", paused);
        org.springframework.test.util.ReflectionTestUtils.setField(w2, "id", 102L);

        PageRequest pageRequest = PageRequest.of(0, 10);
        given(wishlistRepository.findByUserId("user-123", pageRequest))
                .willReturn(new PageImpl<>(List.of(w1, w2), pageRequest, 2));
        given(productVariantRepository.findByProductIdIn(List.of(1L, 2L))).willReturn(List.of(v1, v2));
        given(inventoryRepository.findByVariantIdIn(List.of(11L, 22L)))
                .willReturn(List.of(new Inventory(v1, 5), new Inventory(v2, 3)));
        given(offerService.featuredOffersOfActive(any())).willReturn(Map.of(11L, offer1));
        given(offerService.representativePrice(any(), any()))
                .willReturn(BigDecimal.valueOf(15000), BigDecimal.valueOf(10000));

        Page<WishlistResponse> page = wishlistService.getWishlistResponses("user-123", pageRequest);

        assertThat(page.getContent()).hasSize(2);
        assertThat(page.getContent().get(0).price()).isEqualByComparingTo(BigDecimal.valueOf(15000));
        assertThat(page.getContent().get(0).listPrice()).isEqualByComparingTo(BigDecimal.valueOf(20000));
        assertThat(page.getContent().get(0).stockQuantity()).isEqualTo(5);
        assertThat(page.getContent().get(0).available()).isTrue();
        assertThat(page.getContent().get(1).available()).isFalse();
        verify(productVariantRepository).findByProductIdIn(List.of(1L, 2L));
    }
}
