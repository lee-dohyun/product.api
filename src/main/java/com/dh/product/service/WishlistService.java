package com.dh.product.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.domain.Inventory;
import com.dh.product.domain.Offer;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.WishlistItem;
import com.dh.product.dto.WishlistResponse;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.repository.WishlistRepository;
import com.dh.product.service.offer.OfferService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WishlistService {

    private final WishlistRepository wishlistRepository;
    private final ProductRepository productRepository;
    private final ProductVariantRepository productVariantRepository;
    private final InventoryRepository inventoryRepository;
    private final OfferService offerService;
    private final GuestWishlistStore guestStore;

    @Transactional
    public Long addWishlist(String userId, Long productId) {
        if (wishlistRepository.existsByUserIdAndProductId(userId, productId)) {
            throw new IllegalStateException("Already added to wishlist");
        }
        Product product = findVisibleProduct(productId);

        WishlistItem item = new WishlistItem(userId, product);
        WishlistItem saved = wishlistRepository.save(item);
        return saved.getId();
    }

    @Transactional(readOnly = true)
    public Page<WishlistItem> getWishlists(String userId, Pageable pageable) {
        return wishlistRepository.findByUserId(userId, pageable);
    }

    /**
     * 찜 목록을 대표가·정가·썸네일·재고·노출 여부와 함께 배치 조회해 반환한다(N+1 방지, product.api#177).
     * 미공개 {@code DRAFT} 상품은 리포지토리 쿼리에서 제외되고, {@code PAUSED}/{@code ARCHIVED} 및
     * 품절 상품은 {@code available=false} 로 표시된다.
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @Transactional(readOnly = true)
    public Page<WishlistResponse> getWishlistResponses(String userId, Pageable pageable) {
        Page<WishlistItem> page = wishlistRepository.findByUserId(userId, pageable);
        return new PageImpl<>(enrich(page.getContent()), page.getPageable(), page.getTotalElements());
    }

    /** 비회원 찜 추가. 이미 찜한 상품이면 그대로 둔다(gateway#479). */
    @Transactional(readOnly = true)
    public void addGuestWishlist(String guestId, Long productId) {
        findVisibleProduct(productId);
        guestStore.add(guestId, productId);
    }

    /** 비회원 찜 목록. 삭제됐거나 미공개인 상품을 빼는 규칙은 계정 찜과 같다(gateway#479). */
    @Transactional(readOnly = true)
    public Page<WishlistResponse> getGuestWishlistResponses(String guestId, Pageable pageable) {
        List<Long> ids = guestStore.productIds(guestId);
        Map<Long, Product> products = productRepository.findAllById(ids).stream()
                .filter(p -> p.getStatus() != ProductStatus.DRAFT)
                .collect(Collectors.toMap(Product::getId, p -> p));
        List<WishlistItem> items = ids.stream()
                .filter(products::containsKey)
                .map(id -> new WishlistItem(null, products.get(id)))
                .toList();
        List<WishlistItem> page = items.stream()
                .skip(pageable.getOffset())
                .limit(pageable.getPageSize())
                .toList();
        return new PageImpl<>(enrich(page), pageable, items.size());
    }

    // 숨김 상품은 고객에게 "없는 상품"이다(product.api#74) - 존재 여부를 구분해 알려 주지 않는다.
    private Product findVisibleProduct(Long productId) {
        return productRepository.findById(productId)
                .filter(Product::isPubliclyVisible)
                .orElseThrow(() -> new IllegalArgumentException("Product not found"));
    }

    private List<WishlistResponse> enrich(List<WishlistItem> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = items.stream()
                .map(w -> w.getProduct().getId())
                .distinct()
                .toList();
        Map<Long, List<ProductVariant>> variantsByProduct = productVariantRepository.findByProductIdIn(productIds)
                .stream()
                .collect(Collectors.groupingBy(v -> v.getProduct().getId()));
        List<Long> variantIds = variantsByProduct.values().stream()
                .flatMap(List::stream)
                .map(ProductVariant::getId)
                .toList();
        Map<Long, Integer> stockByVariant = variantIds.isEmpty()
                ? Map.of()
                : inventoryRepository.findByVariantIdIn(variantIds).stream()
                        .collect(Collectors.toMap(inv -> inv.getVariant().getId(), Inventory::getQuantity));
        Map<Long, Offer> featuredByVariant = offerService.featuredOffersOfActive(variantsByProduct.values());

        return items.stream()
                .map(item -> {
                    Product p = item.getProduct();
                    List<ProductVariant> variants = variantsByProduct.getOrDefault(p.getId(), List.of());
                    BigDecimal price = offerService.representativePrice(variants, featuredByVariant);
                    int stock = variants.stream()
                            .filter(ProductVariant::isActive)
                            .mapToInt(v -> stockByVariant.getOrDefault(v.getId(), 0))
                            .sum();
                    String thumbnailUrl = p.getImages().isEmpty() ? null : p.getImages().get(0).getImageUrl();
                    boolean available = p.isPubliclyVisible() && stock > 0;
                    return new WishlistResponse(
                            item.getId(),
                            p.getId(),
                            p.getName(),
                            price,
                            p.getListPrice(),
                            thumbnailUrl,
                            stock,
                            available);
                })
                .toList();
    }

    /**
     * 상품 카드 여러 장의 찜 여부를 한 번에 표시하기 위한 조회(gateway#304).
     * 목록 API 는 페이지 단위(기본 10건)라 "이 상품을 찜했는가"를 판정할 수 없다.
     */
    @Transactional(readOnly = true)
    public List<Long> getWishlistProductIds(String userId) {
        return wishlistRepository.findProductIdsByUserId(userId);
    }

    @Transactional
    public void removeWishlist(String userId, Long productId) {
        wishlistRepository.findByUserIdAndProductId(userId, productId)
                .ifPresent(wishlistRepository::delete);
    }
}
