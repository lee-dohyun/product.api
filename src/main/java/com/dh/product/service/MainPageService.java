package com.dh.product.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;

import com.dh.product.config.CacheNames;
import com.dh.product.config.SingleFlight;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.dh.product.domain.Banner;
import com.dh.product.domain.Category;
import com.dh.product.domain.Inventory;
import com.dh.product.domain.Offer;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductVariant;
import com.dh.product.dto.BannerDtos.BannerResponse;
import com.dh.product.dto.ProductDtos.ProductSummaryResponse;
import com.dh.product.repository.BannerRepository;
import com.dh.product.repository.CategoryRepository;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.service.offer.OfferService;

@Service
@Transactional(readOnly = true)
public class MainPageService {

    private static final Logger log = LoggerFactory.getLogger(MainPageService.class);

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductVariantRepository productVariantRepository;
    private final InventoryRepository inventoryRepository;
    private final BannerRepository bannerRepository;
    private final OfferService offerService;
    private final SingleFlight singleFlight;
    private final ProductSalesClient productSalesClient;
    private final TransactionTemplate readOnlyTransaction;

    public MainPageService(
            ProductRepository productRepository,
            CategoryRepository categoryRepository,
            ProductVariantRepository productVariantRepository,
            InventoryRepository inventoryRepository,
            BannerRepository bannerRepository,
            OfferService offerService,
            SingleFlight singleFlight,
            ProductSalesClient productSalesClient,
            PlatformTransactionManager transactionManager) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.productVariantRepository = productVariantRepository;
        this.inventoryRepository = inventoryRepository;
        this.bannerRepository = bannerRepository;
        this.offerService = offerService;
        this.singleFlight = singleFlight;
        this.productSalesClient = productSalesClient;
        this.readOnlyTransaction = new TransactionTemplate(transactionManager);
        this.readOnlyTransaction.setReadOnly(true);
    }

    // 이 클래스의 @Cacheable 메서드는 본문을 SingleFlight 로 감싼다(posselect-shell#27). 캐시가 비는 순간
    // 동시에 들어온 요청이 전부 DB 로 내려가지 않고 한 요청만 읽는다. 캐시 히트 경로는 건드리지 않는다.
    // @Cacheable(sync = true) 를 쓰지 않는 이유는 SingleFlight 주석 참고.

    /**
     * 판매량 상위에서 받아 올 후보 수. 그 사이 숨겨지거나 삭제된 상품이 섞여 있어 노출 개수(최대 20)보다 넉넉히 받는다.
     */
    private static final int BEST_CANDIDATES = 100;

    /**
     * 베스트 상품 — 최근 판매량 상위의 LIVE 상품(gateway#414). 판매 데이터가 모자라거나 order.api 가 답하지 못하면
     * 나머지를 최신 등록순으로 채운다. 그 결과도 캐시되므로 장애가 풀려도 TTL(5분)만큼 최신순이 남을 수 있다.
     *
     * <p>클래스 레벨 트랜잭션에서 일부러 뺀다({@code NOT_SUPPORTED}) — 그대로 두면 원격 호출을 기다리는 동안(그리고
     * SingleFlight 에서 다른 요청의 적재를 기다리는 동안) DB 커넥션을 쥔다. DB 조회는 호출이 끝난 뒤 따로 묶는다.
     */
    @Cacheable(cacheNames = CacheNames.MAIN_BEST)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<ProductSummaryResponse> getBestProducts(int limit) {
        return singleFlight.load(CacheNames.MAIN_BEST + ":" + limit, () -> {
            List<Long> ranking = topSellingProductIds();
            return readOnlyTransaction.execute(status -> toSummaryResponses(pickBest(ranking, limit)));
        });
    }

    private List<Long> topSellingProductIds() {
        try {
            return productSalesClient.topSellingProductIds(BEST_CANDIDATES);
        } catch (RuntimeException e) {
            log.warn("판매량을 조회하지 못해 베스트 상품을 최신순으로 대신한다", e);
            return List.of();
        }
    }

    private List<Product> pickBest(List<Long> ranking, int limit) {
        Map<Long, Product> liveById = productRepository.findByIdInAndStatus(ranking, ProductStatus.LIVE).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        // 순위는 조회 결과가 아니라 ranking 의 순서다 - IN 조회는 순서를 보장하지 않는다.
        Map<Long, Product> picked = new LinkedHashMap<>();
        ranking.stream().map(liveById::get).filter(Objects::nonNull).limit(limit)
                .forEach(p -> picked.put(p.getId(), p));
        if (picked.size() < limit) {
            // limit 건을 읽으면 이미 고른 상품과 전부 겹쳐도 모자란 만큼은 항상 채워진다.
            for (Product p : productRepository.findByStatusOrderByIdDesc(ProductStatus.LIVE, PageRequest.of(0, limit))) {
                if (picked.size() == limit) {
                    break;
                }
                picked.putIfAbsent(p.getId(), p);
            }
        }
        return List.copyOf(picked.values());
    }

    @Cacheable(cacheNames = CacheNames.MAIN_NEW)
    public List<ProductSummaryResponse> getNewProducts(int limit) {
        return singleFlight.load(CacheNames.MAIN_NEW + ":" + limit, () -> {
            List<Product> products = productRepository.findByStatusOrderByCreatedAtDesc(ProductStatus.LIVE, PageRequest.of(0, limit));
            return toSummaryResponses(products);
        });
    }

    /** 카테고리별 영역에서 대분류 하나당 보여줄 상품 수. */
    private static final int PER_CATEGORY_LIMIT = 2;

    /**
     * 대분류별 최신 상품 목록.
     *
     * <p>키가 {@code Long}이 아니라 {@code String}인 것은 Redis 캐시 왕복 때문이다 - JSON
     * 오브젝트의 키는 항상 문자열이라 {@code Map<Long, ...>}으로 선언하면 캐시 히트 시
     * 선언 타입과 실제 타입이 어긋나 응답을 쓸 때 터진다(product.api#33).
     *
     * <p>상품은 <b>중분류</b>에 달리므로 대분류 id 로만 조회하면 아무것도 안 나온다.
     * 카탈로그가 2뎁스로 채워지자 이 영역이 통째로 비어버렸다 - 그전엔 상품이 1건뿐이었고
     * 그게 우연히 대분류에 직접 달려 있어서 드러나지 않았다.
     */
    @Cacheable(cacheNames = CacheNames.MAIN_BY_CATEGORY)
    public Map<String, List<ProductSummaryResponse>> getProductsByCategory() {
        return singleFlight.load(CacheNames.MAIN_BY_CATEGORY, this::loadProductsByCategory);
    }

    private Map<String, List<ProductSummaryResponse>> loadProductsByCategory() {
        // findAll() 이 아니라 정렬 조회를 쓴다. 아래 picked 는 LinkedHashMap 이라 순회 순서가
        // 그대로 응답 맵의 키 순서가 되고, store.front 메인 페이지의 카테고리 섹션 순서가 된다 -
        // 정렬이 없으면 그 순서가 힙 순서(비결정적)를 따라간다.
        List<Category> all = CategoryVisibility.visible(
                categoryRepository.findAllByOrderBySortOrderAscIdAsc(), productRepository.findCategoryIdsWithLiveProduct());
        if (all.isEmpty()) {
            return Map.of();
        }

        // 대분류마다 따로 조회하지 않고 한 번에, 대분류당 PER_CATEGORY_LIMIT 건만 가져온다(product.api#160).
        List<ProductRepository.RootProductId> newest = productRepository.findNewestLiveIdsPerRoot(PER_CATEGORY_LIMIT);
        Map<Long, Product> productById = productRepository.findAllById(
                newest.stream().map(ProductRepository.RootProductId::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));

        Map<Long, List<Product>> picked = new LinkedHashMap<>();
        for (Category root : all) {
            if (root.getParent() == null) {
                picked.put(root.getId(), new ArrayList<>());
            }
        }
        // 조회 결과가 이미 대분류 안에서 최신순이다. 조회 사이에 상품이 삭제되거나 대분류가 추가되면
        // 한쪽에만 있을 수 있으므로 양쪽에 다 있는 것만 담는다.
        for (ProductRepository.RootProductId row : newest) {
            List<Product> products = picked.get(row.getRootId());
            Product product = productById.get(row.getProductId());
            if (products != null && product != null) {
                products.add(product);
            }
        }

        // 요약 변환은 전체를 모아 한 번만 한다 - 대분류마다 부르면 variant/재고 조회가
        // 대분류 수만큼 반복된다.
        Map<Long, ProductSummaryResponse> summaryById = toSummaryResponses(
                picked.values().stream().flatMap(List::stream).toList()).stream()
                .collect(Collectors.toMap(ProductSummaryResponse::id, summary -> summary));

        Map<String, List<ProductSummaryResponse>> result = new LinkedHashMap<>();
        picked.forEach((rootId, products) -> result.put(
                String.valueOf(rootId),
                products.stream().map(p -> summaryById.get(p.getId())).filter(Objects::nonNull).toList()));
        return result;
    }

    /**
     * 메인 페이지 프로모션 배너 목록을 반환합니다.
     *
     * <p>노출 기간은 DB 를 읽을 때 판정한다. 관리자의 쓰기는 캐시를 바로 비우지만, 시각이 흘러
     * 기간이 시작·종료되는 순간에는 비우는 주체가 없어 캐시 TTL(10분)만큼 늦게 반영될 수 있다.
     */
    @Cacheable(cacheNames = CacheNames.MAIN_BANNERS)
    public List<BannerResponse> getBanners() {
        return singleFlight.load(CacheNames.MAIN_BANNERS, this::loadBanners);
    }

    private List<BannerResponse> loadBanners() {
        log.info("[MainPageService/getBanners] 메인 페이지 배너 DB 조회 요청");
        List<Banner> banners = bannerRepository.findVisible(Instant.now());
        return banners.stream()
                .map(b -> new BannerResponse(
                        b.getId(),
                        b.getTitle(),
                        b.getSubtitle(),
                        b.getImageUrl(),
                        b.getLink(),
                        b.getBgColor()
                ))
                .toList();
    }

    private List<ProductSummaryResponse> toSummaryResponses(List<Product> products) {
        if (products.isEmpty()) {
            return List.of();
        }

        List<Long> productIds = products.stream().map(Product::getId).toList();
        Map<Long, List<ProductVariant>> variantsByProduct = productVariantRepository.findByProductIdIn(productIds)
                .stream()
                .collect(Collectors.groupingBy(v -> v.getProduct().getId()));

        List<Long> variantIds = variantsByProduct.values().stream()
                .flatMap(List::stream)
                .map(ProductVariant::getId)
                .toList();

        Map<Long, Integer> stockByVariant = stockByVariantId(variantIds);
        // 대표 오퍼도 목록 전체에 대해 한 번만 조회한다 - 상품마다 조회하면 N+1(product.api#72).
        Map<Long, Offer> featuredByVariant = offerService.featuredOffersOfActive(variantsByProduct.values());

        return products.stream()
                .map(p -> {
                    List<ProductVariant> variants = variantsByProduct.getOrDefault(p.getId(), List.of());
                    return new ProductSummaryResponse(
                            p.getId(),
                            p.getCategory().getId(),
                            p.getName(),
                            offerService.representativePrice(variants, featuredByVariant),
                            totalStock(variants, stockByVariant),
                            p.getImages().isEmpty() ? null : p.getImages().get(0).getImageUrl(),
                            p.getListPrice(),
                            p.getRatingAvg(),
                            p.getReviewCount(),
                            p.getShippingBadge(),
                            p.isFreeShipping(),
                            p.getBrand());
                })
                .toList();
    }

    private Map<Long, Integer> stockByVariantId(List<Long> variantIds) {
        if (variantIds.isEmpty()) {
            return Map.of();
        }
        return inventoryRepository.findByVariantIdIn(variantIds).stream()
                .collect(Collectors.toMap(inv -> inv.getVariant().getId(), Inventory::getQuantity));
    }

    private int totalStock(List<ProductVariant> variants, Map<Long, Integer> stockByVariant) {
        return variants.stream()
                .filter(ProductVariant::isActive)
                .mapToInt(v -> stockByVariant.getOrDefault(v.getId(), 0))
                .sum();
    }
}
