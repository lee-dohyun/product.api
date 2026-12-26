package com.dh.product.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.dh.product.domain.Inventory;
import com.dh.product.domain.Offer;
import com.dh.product.domain.OfferStatus;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductOption;
import com.dh.product.domain.ProductOptionValue;
import com.dh.product.domain.ProductPolicy;
import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.Seller;
import com.dh.product.domain.ShippingFeeType;
import com.dh.product.dto.CartDtos.CartResponse;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.service.offer.OfferService;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private ProductVariantRepository productVariantRepository;

    @Mock
    private PurchaseRules purchaseRules;

    @Mock
    private InventoryRepository inventoryRepository;

    @Mock
    private OfferService offerService;

    @InjectMocks
    private CartService cartService;

    @BeforeEach
    void setUp() {
        // leniency for tests that don't need Redis
        org.mockito.Mockito.lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void getCart_ReturnsEmptyResponse_WhenCartIsEmpty() {
        given(valueOperations.get("cart:user1")).willReturn(null);

        CartResponse response = cartService.getCart("user1");

        assertThat(response.items()).isEmpty();
        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void addItem_ThrowsException_WhenVariantNotFound() {
        given(productVariantRepository.findById(999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> cartService.addItem("user1", 999L, 1))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("variant not found");
    }

    @Test
    void addItem_AddsItemAndCalculatesTotal_WhenCartIsInitiallyEmpty() {
        // given
        given(valueOperations.get("cart:user1")).willReturn(null); // empty cart

        Product product = new Product();
        product.setName("Test Product");
        product.setDescription("Desc");
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());

        ProductVariant variant = new ProductVariant(product, "Opt1", BigDecimal.valueOf(100));
        org.springframework.test.util.ReflectionTestUtils.setField(variant, "id", 1L);
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 100L);
        given(productVariantRepository.findById(1L)).willReturn(Optional.of(variant));
        given(inventoryRepository.findByVariantId(1L)).willReturn(Optional.of(new Inventory(variant, 10)));
        given(inventoryRepository.findByVariantIdIn(Set.of(1L))).willReturn(List.of(new Inventory(variant, 10)));
        given(offerService.featuredOffersOfActive(any())).willReturn(Map.of());

        given(productVariantRepository.findAllById(Set.of(1L))).willReturn(List.of(variant));

        // when
        CartResponse response = cartService.addItem("user1", 1L, 2);

        // then
        verify(valueOperations).set(eq("cart:user1"), anyString(), any());
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).variantId()).isEqualTo(1L);
        assertThat(response.items().get(0).quantity()).isEqualTo(2);
        assertThat(response.items().get(0).stockQuantity()).isEqualTo(10);
        assertThat(response.items().get(0).available()).isTrue();
        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.valueOf(200)); // 100 * 2
    }

    @Test
    void addItem_RejectsInactiveVariantAndInsufficientStock() {
        Product product = new Product();
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 100L);

        ProductVariant inactive = new ProductVariant(product, "OFF", BigDecimal.valueOf(100));
        inactive.setActive(false);
        org.springframework.test.util.ReflectionTestUtils.setField(inactive, "id", 5L);
        given(productVariantRepository.findById(5L)).willReturn(Optional.of(inactive));
        given(valueOperations.get("cart:user1")).willReturn(null);

        assertThatThrownBy(() -> cartService.addItem("user1", 5L, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("판매 중지");

        ProductVariant active = new ProductVariant(product, "LOW", BigDecimal.valueOf(100));
        org.springframework.test.util.ReflectionTestUtils.setField(active, "id", 6L);
        given(productVariantRepository.findById(6L)).willReturn(Optional.of(active));
        given(inventoryRepository.findByVariantId(6L)).willReturn(Optional.of(new Inventory(active, 2)));

        assertThatThrownBy(() -> cartService.addItem("user1", 6L, 3))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("재고가 부족");
    }

    @Test
    void getCart_UsesOfferPriceAndPopulatesOptionSummaryStockAndAvailability() {
        given(valueOperations.get("cart:user1")).willReturn("{\"1\":2}");

        Product product = new Product();
        product.setName("티셔츠");
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 100L);

        ProductOption color = new ProductOption(product, "색상");
        ProductOption size = new ProductOption(product, "사이즈");
        ProductVariant variant = new ProductVariant(product, "TSH-BLK-L", BigDecimal.valueOf(20000));
        variant.getOptionValues().add(new ProductOptionValue(color, "블랙"));
        variant.getOptionValues().add(new ProductOptionValue(size, "L"));
        org.springframework.test.util.ReflectionTestUtils.setField(variant, "id", 1L);

        Offer offer = new Offer(product.getSeller(), variant, BigDecimal.valueOf(15000), OfferStatus.ACTIVE);
        given(productVariantRepository.findAllById(Set.of(1L))).willReturn(List.of(variant));
        given(inventoryRepository.findByVariantIdIn(Set.of(1L))).willReturn(List.of(new Inventory(variant, 7)));
        given(offerService.featuredOffersOfActive(any())).willReturn(Map.of(1L, offer));

        CartResponse response = cartService.getCart("user1");

        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).price()).isEqualByComparingTo(BigDecimal.valueOf(15000));
        assertThat(response.items().get(0).optionSummary()).isEqualTo("블랙 / L");
        assertThat(response.items().get(0).stockQuantity()).isEqualTo(7);
        assertThat(response.items().get(0).available()).isTrue();
        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.valueOf(30000));
    }

    /** product.api#74 - 숨김 상품의 SKU 는 순번 id 로 추측해 담을 수 있으므로 없는 SKU 와 똑같이 거부한다. */
    @Test
    void addItem_RejectsVariantOfHiddenProduct() {
        Product draft = new Product();
        draft.setStatus(ProductStatus.DRAFT);
        ProductVariant variant = new ProductVariant(draft, "Opt1", BigDecimal.valueOf(100));
        given(productVariantRepository.findById(7L)).willReturn(Optional.of(variant));

        assertThatThrownBy(() -> cartService.addItem("user1", 7L, 1))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void updateItem_RemovesItem_WhenQuantityIsZero() {
        // given
        String existingJson = "{\"1\":2}";
        given(valueOperations.get("cart:user1")).willReturn(existingJson);

        // when
        CartResponse response = cartService.updateItem("user1", 1L, 0);

        // then
        verify(valueOperations).set(eq("cart:user1"), eq("{}"), any());
        assertThat(response.items()).isEmpty();
        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void removeItem_RemovesVariantFromCart() {
        // given
        String existingJson = "{\"1\":2, \"2\":1}";
        given(valueOperations.get("cart:user1")).willReturn(existingJson);

        Product product = new Product();
        product.setName("Product2");
        product.setDescription("Desc");
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());

        ProductVariant variant2 = new ProductVariant(product, "Opt2", BigDecimal.valueOf(50));
        org.springframework.test.util.ReflectionTestUtils.setField(variant2, "id", 2L);
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 101L);

        given(productVariantRepository.findAllById(Set.of(2L))).willReturn(List.of(variant2));

        // when
        CartResponse response = cartService.removeItem("user1", 1L);

        // then
        verify(valueOperations).set(eq("cart:user1"), eq("{\"2\":1}"), any());
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).variantId()).isEqualTo(2L);
        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.valueOf(50));
    }

    @Test
    void clear_DeletesCartKeyFromRedis() {
        cartService.clear("user1");
        verify(redisTemplate).delete("cart:user1");
    }

    /** product.api#97 - 판매 규칙 위반이면 장바구니에 쓰지 않는다. 같은 상품의 SKU 합계로 판정한다. */
    @Test
    void addItem_RejectedByPurchaseRules_DoesNotWriteCart() {
        Product product = new Product();
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 100L);
        ProductVariant v1 = new ProductVariant(product, "S", BigDecimal.valueOf(100));
        ProductVariant v2 = new ProductVariant(product, "M", BigDecimal.valueOf(100));
        org.springframework.test.util.ReflectionTestUtils.setField(v1, "id", 1L);
        org.springframework.test.util.ReflectionTestUtils.setField(v2, "id", 2L);
        given(productVariantRepository.findById(2L)).willReturn(Optional.of(v2));
        given(inventoryRepository.findByVariantId(2L)).willReturn(Optional.of(new Inventory(v2, 10)));
        given(valueOperations.get("cart:user1")).willReturn("{\"1\":2}");
        given(productVariantRepository.findAllById(any())).willReturn(List.of(v1, v2));
        org.mockito.BDDMockito.willThrow(new PurchaseRuleViolationException("최대 2개"))
                .given(purchaseRules).checkCart(100L, 3);

        assertThatThrownBy(() -> cartService.addItem("user1", 2L, 1))
                .isInstanceOf(PurchaseRuleViolationException.class);
        verify(valueOperations, org.mockito.Mockito.never()).set(anyString(), anyString(), any());
    }

    /** gateway#322 - 장바구니 배송비는 주문과 같은 계산기로, 상품 판매 정책에서 나온다. */
    @Test
    void getCart_ReportsShippingFeeFromProductPolicy_SeparatelyFromItemTotal() {
        given(valueOperations.get("cart:user1")).willReturn("{\"1\":2}");

        Product product = new Product();
        product.setName("유료배송 상품");
        product.setStatus(ProductStatus.LIVE);
        product.setSeller(seller());
        ProductVariant variant = new ProductVariant(product, "Opt1", BigDecimal.valueOf(10000));
        org.springframework.test.util.ReflectionTestUtils.setField(variant, "id", 1L);
        org.springframework.test.util.ReflectionTestUtils.setField(product, "id", 100L);
        given(productVariantRepository.findAllById(Set.of(1L))).willReturn(List.of(variant));

        ProductPolicy policy = new ProductPolicy(100L);
        policy.setShippingFeeType(ShippingFeeType.CONDITIONAL);
        policy.setShippingFee(BigDecimal.valueOf(3000));
        policy.setFreeShippingThreshold(BigDecimal.valueOf(50000));
        given(purchaseRules.policiesOf(List.of(100L))).willReturn(java.util.Map.of(100L, policy));

        CartResponse response = cartService.getCart("user1");

        assertThat(response.totalPrice()).isEqualByComparingTo(BigDecimal.valueOf(20000));
        assertThat(response.shippingFee()).isEqualByComparingTo(BigDecimal.valueOf(3000));
    }

    /** gateway#447 - 장바구니 항목에 상품의 isDemo 여부를 그대로 싣는다. */
    @Test
    void getCart_ReportsIsDemoFlagForDemoAndRealItems() {
        given(valueOperations.get("cart:user1")).willReturn("{\"1\":1, \"2\":1}");

        Product demoProduct = new Product();
        demoProduct.setName("데모 상품");
        demoProduct.setStatus(ProductStatus.LIVE);
        demoProduct.setSeller(seller());
        demoProduct.setDemo(true);
        org.springframework.test.util.ReflectionTestUtils.setField(demoProduct, "id", 100L);
        ProductVariant demoVariant = new ProductVariant(demoProduct, "Opt1", BigDecimal.valueOf(1000));
        org.springframework.test.util.ReflectionTestUtils.setField(demoVariant, "id", 1L);

        Product realProduct = new Product();
        realProduct.setName("실상품");
        realProduct.setStatus(ProductStatus.LIVE);
        realProduct.setSeller(seller());
        org.springframework.test.util.ReflectionTestUtils.setField(realProduct, "id", 101L);
        ProductVariant realVariant = new ProductVariant(realProduct, "Opt2", BigDecimal.valueOf(2000));
        org.springframework.test.util.ReflectionTestUtils.setField(realVariant, "id", 2L);

        given(productVariantRepository.findAllById(Set.of(1L, 2L))).willReturn(List.of(demoVariant, realVariant));

        CartResponse response = cartService.getCart("user1");

        assertThat(response.items()).hasSize(2);
        assertThat(response.items().get(0).isDemo()).isTrue();
        assertThat(response.items().get(1).isDemo()).isFalse();
    }

    private static Seller seller() {
        Seller seller = new Seller();
        org.springframework.test.util.ReflectionTestUtils.setField(seller, "id", 1L);
        return seller;
    }
}
