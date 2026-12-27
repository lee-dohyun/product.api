package com.dh.product.service;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Nulls;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;

import com.dh.product.config.CacheNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.domain.Category;
import com.dh.product.domain.Inventory;
import com.dh.product.domain.Offer;
import com.dh.product.domain.OfferStatus;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductImage;
import com.dh.product.domain.ProductOption;
import com.dh.product.domain.ProductOptionValue;
import com.dh.product.domain.ProductPolicy;
import com.dh.product.domain.ProductStatus;
import com.dh.product.domain.ProductVariant;
import com.dh.product.domain.Seller;
import com.dh.product.domain.ShippingFeeType;
import com.dh.product.dto.ProductDtos.CategoryResponse;
import com.dh.product.dto.ProductDtos.CreateOptionRequest;
import com.dh.product.dto.ProductDtos.CreateOptionValueRequest;
import com.dh.product.dto.ProductDtos.CreateVariantRequest;
import com.dh.product.dto.ProductDtos.OptionResponse;
import com.dh.product.dto.ProductDtos.OptionValueResponse;
import com.dh.product.dto.ProductDtos.ProductCreateRequest;
import com.dh.product.dto.ProductDtos.ProductImageResponse;
import com.dh.product.dto.ProductDtos.ProductResponse;
import com.dh.product.dto.ProductDtos.ProductManagementSummary;
import com.dh.product.dto.SellerDtos.PublicSellerInfo;
import com.dh.product.dto.ProductDtos.ProductSummaryResponse;
import com.dh.product.dto.ProductDtos.ProductUpdateRequest;
import com.dh.product.dto.ProductDtos.UpdateVariantRequest;
import com.dh.product.dto.ProductDtos.VariantOptionValueResponse;
import com.dh.product.dto.ProductDtos.VariantResolveResponse;
import com.dh.product.dto.ProductDtos.VariantResponse;
import com.dh.product.repository.CategoryRepository;
import com.dh.product.repository.InventoryRepository;
import com.dh.product.repository.ProductOptionRepository;
import com.dh.product.repository.ProductOptionValueRepository;
import com.dh.product.repository.ProductRepository;
import com.dh.product.repository.ProductVariantRepository;
import com.dh.product.service.offer.OfferService;
import com.dh.product.repository.SellerRepository;

@Service
@Transactional(readOnly = true)
public class ProductService {

    private static final String PRODUCT_CACHE = CacheNames.PRODUCT;

    // 자사 판매자. V14 가 id=1 로 시드하고 order.api V6 의 order_items.seller_id=1 과 맞춰 둔 값이다
    // (product.api#29). 협력사 포털이 생기기 전까지 등록되는 상품은 전부 여기에 귀속된다.
    private static final Long FIRST_PARTY_SELLER_ID = 1L;
    private static final int MAX_SEARCH_TOKENS = 8;

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductVariantRepository productVariantRepository;
    private final ProductOptionRepository productOptionRepository;
    private final ProductOptionValueRepository productOptionValueRepository;
    private final InventoryRepository inventoryRepository;
    private final InventoryService inventoryService;
    private final SellerRepository sellerRepository;
    private final OfferService offerService;
    private final PurchaseRules purchaseRules;

    public ProductService(
            ProductRepository productRepository,
            CategoryRepository categoryRepository,
            ProductVariantRepository productVariantRepository,
            ProductOptionRepository productOptionRepository,
            ProductOptionValueRepository productOptionValueRepository,
            InventoryRepository inventoryRepository,
            InventoryService inventoryService,
            SellerRepository sellerRepository,
            OfferService offerService,
            PurchaseRules purchaseRules) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.productVariantRepository = productVariantRepository;
        this.productOptionRepository = productOptionRepository;
        this.productOptionValueRepository = productOptionValueRepository;
        this.inventoryRepository = inventoryRepository;
        this.inventoryService = inventoryService;
        this.sellerRepository = sellerRepository;
        this.offerService = offerService;
        this.purchaseRules = purchaseRules;
    }

    /**
     * 공개 목록의 한 쪽(product.api#107, #141). 카테고리는 자기 + 모든 하위 카테고리를 포함한다(product.api#102).
     * 상태·카테고리·검색어·가격·재고 조건과 정렬을 전부 쿼리에 넣는다 - 조회 후 걸러내면 쪽이 덜 차고
     * total 이 틀린다.
     *
     * @param includeHidden true 면 LIVE 가 아닌 상품(DRAFT/PAUSED/ARCHIVED)도 포함한다.
     *                      관리자 화면 전용 - 호출부(ProductController)가 staff 역할을 확인한 뒤에만 true 를 준다.
     * @param page 0 부터. 범위 검사는 호출부(ProductController)가 한다.
     */
    public Page<ProductSummaryResponse> listProductsPage(ProductListCondition condition, boolean includeHidden,
            int page, int size) {
        Specification<Product> spec = matching(condition.categoryId(), includeHidden ? null : ProductStatus.LIVE)
                .and(condition.excludeDemo() ? excludeDemo() : Specification.unrestricted())
                .and(textContains(condition.q(), "name", "brand"))
                .and(priceBetween(condition.minPrice(), condition.maxPrice()))
                .and(condition.inStock() ? hasStock() : Specification.unrestricted())
                .and(freeShippingEquals(condition.freeShipping()))
                .and(minRatingAtLeast(condition.minRating()))
                .and(brandEquals(condition.brand()))
                .and(orderedBy(condition.sort()));
        Page<Product> products = productRepository.findAll(spec, PageRequest.of(page, size));
        // toSummaries 는 입력 순서를 그대로 유지한다.
        return new PageImpl<>(toSummaries(products.getContent()), products.getPageable(), products.getTotalElements());
    }

    /**
     * 같은 카테고리의 다른 LIVE 상품을 결정적 순서(리뷰 수·평점·최신 순)로 반환한다(product.api#177).
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    public List<ProductSummaryResponse> getRelatedProducts(Long productId, Long categoryId, int size) {
        if (categoryId == null || size <= 0) {
            return List.of();
        }
        List<Product> related = productRepository.findRelatedLive(categoryId, productId, PageRequest.of(0, size));
        return toSummaries(related);
    }

    /** 카테고리(하위 포함)·상태 조건. null 은 조건 없음. */
    private Specification<Product> matching(Long categoryId, ProductStatus status) {
        Set<Long> categoryIds = categoryId != null ? selfAndDescendants(categoryId) : null;
        return (root, query, cb) -> {
            var predicate = cb.conjunction();
            if (status != null) {
                predicate = cb.and(predicate, cb.equal(root.get("status"), status));
            }
            if (categoryIds != null) {
                predicate = cb.and(predicate, root.get("category").get("id").in(categoryIds));
            }
            return predicate;
        };
    }

    /** 데모 시드 상품(is_demo = true)을 제외한다(gateway#447). */
    private static Specification<Product> excludeDemo() {
        return (root, query, cb) -> cb.isFalse(root.get("demo"));
    }

    /**
     * 공백으로 구분된 모든 키워드가 컬럼 중 하나 이상에 들어 있는가(대소문자 무시, 토큰 간 AND, 최대 8토큰).
     * 식이 V31 의 트라이그램 인덱스 식 {@code lower(컬럼)} 과 같아야 인덱스를 탄다(product.api#177).
     */
    private static Specification<Product> textContains(String q, String... columns) {
        if (q == null || q.isBlank()) {
            return Specification.unrestricted();
        }
        List<String> tokens = Arrays.stream(q.trim().split("\\s+"))
                .filter(t -> !t.isBlank())
                .limit(MAX_SEARCH_TOKENS)
                .map(t -> "%" + escapeLike(t.toLowerCase()) + "%")
                .toList();
        if (tokens.isEmpty()) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> cb.and(tokens.stream()
                .map(pattern -> cb.or(Arrays.stream(columns)
                        .map(column -> cb.like(cb.lower(asText(root.get(column))), pattern, '\\'))
                        .toArray(Predicate[]::new)))
                .toArray(Predicate[]::new));
    }

    /** 글자 컬럼은 그대로 둔다 - 불필요한 cast 가 붙으면 V31 인덱스 식과 달라진다. 번호 컬럼만 글자로 바꾼다. */
    private static Expression<String> asText(Path<?> column) {
        return column.getJavaType() == String.class ? column.as(String.class) : column.cast(String.class);
    }

    /** 무료배송 여부 필터(null 이면 조건 없음). */
    private static Specification<Product> freeShippingEquals(Boolean freeShipping) {
        if (freeShipping == null) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> Boolean.TRUE.equals(freeShipping)
                ? cb.isTrue(root.get("freeShipping"))
                : cb.isFalse(root.get("freeShipping"));
    }

    /** 최소 평점 필터(포함, null 이면 조건 없음). 평점이 없는(null) 상품은 제외된다. */
    private static Specification<Product> minRatingAtLeast(BigDecimal minRating) {
        if (minRating == null) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("ratingAvg"), minRating);
    }

    /** 브랜드 대소문자 무시 정확 일치 필터(null/공백이면 조건 없음). */
    private static Specification<Product> brandEquals(String brand) {
        if (brand == null || brand.isBlank()) {
            return Specification.unrestricted();
        }
        String normalized = brand.trim().toLowerCase();
        return (root, query, cb) -> cb.equal(cb.lower(root.get("brand")), normalized);
    }

    /**
     * 대표가가 범위 안인 상품. 상품마다 서브쿼리를 돌리지 않고 한 번 집계한 결과에 IN 으로 맞춘다 -
     * 상품 3만 건 격리 DB 에서 상품마다 구하면 정렬 한 번이 593ms, 집계하면 204ms 였다(gateway#413).
     */
    private static Specification<Product> priceBetween(Long minPrice, Long maxPrice) {
        if (minPrice == null && maxPrice == null) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> {
            Subquery<Long> priced = query.subquery(Long.class);
            Root<ProductVariant> variant = priced.from(ProductVariant.class);
            Expression<BigDecimal> price = representativePrice(variant, cb);
            List<Predicate> range = new ArrayList<>();
            if (minPrice != null) {
                range.add(cb.greaterThanOrEqualTo(price, BigDecimal.valueOf(minPrice)));
            }
            if (maxPrice != null) {
                range.add(cb.lessThanOrEqualTo(price, BigDecimal.valueOf(maxPrice)));
            }
            Expression<Long> productId = variant.get("product").get("id");
            priced.select(productId)
                    .where(cb.isTrue(variant.get("active")))
                    .groupBy(productId)
                    .having(range.toArray(Predicate[]::new));
            return root.get("id").in(priced);
        };
    }

    /**
     * 화면에 보이는 대표가({@link OfferService#representativePrice})와 같은 값의 집계식(gateway#413) -
     * 활성 SKU 마다 ACTIVE 오퍼 최저가(없으면 SKU 가격), 그중 최저. 규칙을 바꾸면 양쪽을 함께 고친다.
     * {@code variant} 를 활성 SKU 로 한정하고 상품별로 묶는 것은 호출부가 한다.
     */
    private static Expression<BigDecimal> representativePrice(From<?, ProductVariant> variant, CriteriaBuilder cb) {
        Join<ProductVariant, Offer> offer = variant.join(Offer.class, JoinType.LEFT);
        offer.on(cb.equal(offer.get("variant"), variant), cb.equal(offer.get("status"), OfferStatus.ACTIVE));
        return cb.min(cb.coalesce(offer.<BigDecimal>get("price"), variant.<BigDecimal>get("price")));
    }

    /** 활성 SKU 중 하나라도 재고가 있는가. 목록의 「품절」 표시(활성 SKU 재고 합계 0)의 반대다. */
    private static Specification<Product> hasStock() {
        return (root, query, cb) -> {
            Subquery<Integer> stocked = query.subquery(Integer.class);
            Root<Inventory> inventory = stocked.from(Inventory.class);
            Join<Inventory, ProductVariant> variant = inventory.join("variant");
            stocked.select(cb.literal(1)).where(
                    cb.equal(variant.get("product"), root),
                    cb.isTrue(variant.get("active")),
                    cb.greaterThan(inventory.get("quantity"), 0));
            return cb.exists(stocked);
        };
    }

    /** 정렬만 얹는다(조건 없음). 개수 쿼리에는 정렬을 붙이지 않는다. */
    private static Specification<Product> orderedBy(ProductSort sort) {
        return (root, query, cb) -> {
            if (query.getResultType() == Product.class) {
                Order newest = cb.desc(root.get("id"));
                switch (sort) {
                    case LATEST -> query.orderBy(newest);
                    case PRICE_ASC -> query.orderBy(cb.asc(priceOf(root, query, cb), Nulls.LAST), newest);
                    case PRICE_DESC -> query.orderBy(cb.desc(priceOf(root, query, cb), Nulls.LAST), newest);
                    case RATING_DESC -> query.orderBy(
                            cb.desc(root.get("ratingAvg"), Nulls.LAST),
                            cb.desc(root.get("reviewCount")),
                            newest);
                    case REVIEW_COUNT_DESC -> query.orderBy(
                            cb.desc(root.get("reviewCount")),
                            cb.desc(root.get("ratingAvg"), Nulls.LAST),
                            newest);
                    case DISCOUNT_DESC -> query.orderBy(
                            cb.desc(discountRatioOf(root, query, cb), Nulls.LAST),
                            newest);
                }
            }
            return cb.conjunction();
        };
    }

    /**
     * 정렬용 할인율 {@code (listPrice - repPrice) / listPrice}. 정가가 없거나 0 이하이거나 판매가보다 낮으면 null
     * (목록 맨 뒤). 분자·분모는 실수({@code Double})로 계산해 정수 나눗셈 절삭을 피한다.
     */
    private static Expression<Double> discountRatioOf(
            Root<Product> product, CriteriaQuery<?> query, CriteriaBuilder cb) {
        Expression<BigDecimal> repPrice = priceOf(product, query, cb);
        Expression<BigDecimal> listPrice = product.get("listPrice");
        Expression<Double> listDouble = listPrice.as(Double.class);
        Expression<Double> repDouble = repPrice.as(Double.class);
        Expression<Double> ratio = cb.quot(cb.diff(listDouble, repDouble), listDouble).as(Double.class);
        return cb.<Double>selectCase()
                .when(cb.and(
                        cb.isNotNull(listPrice),
                        cb.greaterThan(listPrice, BigDecimal.ZERO),
                        cb.isNotNull(repPrice),
                        cb.greaterThan(listPrice, repPrice)), ratio)
                .otherwise(cb.nullLiteral(Double.class));
    }

    /** 정렬용 대표가. 활성 SKU 를 조인해 상품별로 묶는다. 활성 SKU 가 없는 상품은 null 이다. */
    private static Expression<BigDecimal> priceOf(Root<Product> product, CriteriaQuery<?> query, CriteriaBuilder cb) {
        Join<Product, ProductVariant> variant = product.join("variants", JoinType.LEFT);
        variant.on(cb.isTrue(variant.get("active")));
        query.groupBy(product.get("id"));
        return representativePrice(variant, cb);
    }

    /** LIKE 패턴에서 %, _ 와 이스케이프 문자 자신을 글자 그대로 만든다. */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 카테고리 id 와 그 모든 하위 카테고리 id(깊이 제한 없음). 카테고리는 수십 개라 한 번에 읽어 메모리에서 푼다. */
    private Set<Long> selfAndDescendants(Long categoryId) {
        Map<Long, List<Long>> childrenByParent = categoryRepository.findAll().stream()
                .filter(c -> c.getParent() != null)
                .collect(Collectors.groupingBy(c -> c.getParent().getId(),
                        Collectors.mapping(Category::getId, Collectors.toList())));
        Set<Long> ids = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>(List.of(categoryId));
        while (!queue.isEmpty()) {
            Long id = queue.poll();
            if (ids.add(id)) {
                queue.addAll(childrenByParent.getOrDefault(id, List.of()));
            }
        }
        return ids;
    }

    /**
     * 상품 판매자의 공개 정보(product.front#36). 노출 여부(LIVE) 판정은 호출부가 먼저 한다.
     * 판매자는 LAZY 라 이 트랜잭션 안에서 읽는다(open-in-view 꺼짐).
     */
    public PublicSellerInfo publicSellerInfoOf(Long productId) {
        Seller s = productRepository.findById(productId)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + productId))
                .getSeller();
        return new PublicSellerInfo(s.getName(), s.getRepresentativeName(), s.getBusinessRegistrationNo(),
                s.getMailOrderSalesNo(), s.getAddress(), s.getPhone(), s.getEmail(), s.getCsContact());
    }

    /**
     * 관리자 상품 목록의 한 쪽(admin.front#50, product.api#160) - 상태와 판매자까지. 최신 등록 순.
     *
     * @param status null 이면 전 상태. 호출부(ProductController)가 staff 역할을 확인한 뒤에만 부른다.
     */
    public Page<ProductManagementSummary> listForManagement(ProductStatus status, String q, int page, int size) {
        return listForManagement(status, q, null, 5, page, size);
    }

    /**
     * 관리자 상품 목록의 한 쪽(admin.front#50, product.api#160, gateway#464) - 상태·판매자·재고 요약까지.
     *
     * @param status null 이면 전 상태. 호출부(ProductController)가 staff 역할을 확인한 뒤에만 부른다.
     * @param stockFilter OUT_OF_STOCK / LOW_STOCK / LOW_OR_OUT / IN_STOCK (null 이면 전체)
     */
    public Page<ProductManagementSummary> listForManagement(
            ProductStatus status, String q, String stockFilter, int lowStockThreshold, int page, int size) {
        int threshold = Math.max(1, Math.min(lowStockThreshold, 100));
        Page<Product> found = productRepository.findAll(
                matching(null, status)
                        .and(textContains(q, "name"))
                        .and(stockFilterSpec(stockFilter, threshold))
                        .and(orderedBy(ProductSort.LATEST)),
                PageRequest.of(page, size));
        List<Product> products = found.getContent();
        if (products.isEmpty()) {
            return new PageImpl<>(List.of(), found.getPageable(), found.getTotalElements());
        }
        List<Long> productIds = products.stream().map(Product::getId).toList();
        Map<Long, List<ProductVariant>> variantsByProduct = productVariantRepository.findByProductIdIn(productIds)
                .stream()
                .collect(Collectors.groupingBy(v -> v.getProduct().getId()));
        Map<Long, Integer> stockByVariant = stockByVariantId(variantsByProduct.values().stream()
                .flatMap(List::stream)
                .map(ProductVariant::getId)
                .toList());
        // toSummaries 는 입력 순서를 그대로 유지한다 - 같은 인덱스끼리 짝지어 판매자·상태·재고 요약을 붙인다.
        List<ProductSummaryResponse> summaries = toSummaries(products);
        List<ProductManagementSummary> result = new ArrayList<>(summaries.size());
        for (int i = 0; i < summaries.size(); i++) {
            ProductSummaryResponse s = summaries.get(i);
            Product p = products.get(i);
            List<ProductVariant> activeVariants = variantsByProduct.getOrDefault(p.getId(), List.of()).stream()
                    .filter(ProductVariant::isActive)
                    .toList();
            int total = 0;
            int outCount = 0;
            int lowCount = 0;
            for (ProductVariant v : activeVariants) {
                int qty = stockByVariant.getOrDefault(v.getId(), 0);
                total += qty;
                if (qty <= 0) {
                    outCount++;
                } else if (qty <= threshold) {
                    lowCount++;
                }
            }
            result.add(new ProductManagementSummary(
                    s.id(), s.categoryId(), s.name(), s.price(), s.stockQuantity(), s.thumbnailUrl(),
                    p.getStatus().name(), p.getSeller().getId(), p.getSeller().getName(),
                    total, lowCount, outCount));
        }
        return new PageImpl<>(result, found.getPageable(), found.getTotalElements());
    }

    private static Specification<Product> stockFilterSpec(String stockFilter, int threshold) {
        if (stockFilter == null || stockFilter.isBlank()) {
            return Specification.unrestricted();
        }
        return switch (stockFilter.trim().toUpperCase()) {
            case "IN_STOCK" -> hasStock();
            case "OUT_OF_STOCK" -> (root, query, cb) -> {
                Subquery<Integer> outSub = query.subquery(Integer.class);
                Root<Inventory> inv = outSub.from(Inventory.class);
                Join<Inventory, ProductVariant> variant = inv.join("variant");
                outSub.select(cb.literal(1)).where(
                        cb.equal(variant.get("product"), root),
                        cb.isTrue(variant.get("active")),
                        cb.lessThanOrEqualTo(inv.get("quantity"), 0));
                return cb.exists(outSub);
            };
            case "LOW_STOCK" -> (root, query, cb) -> {
                Subquery<Integer> lowSub = query.subquery(Integer.class);
                Root<Inventory> inv = lowSub.from(Inventory.class);
                Join<Inventory, ProductVariant> variant = inv.join("variant");
                lowSub.select(cb.literal(1)).where(
                        cb.equal(variant.get("product"), root),
                        cb.isTrue(variant.get("active")),
                        cb.greaterThan(inv.get("quantity"), 0),
                        cb.lessThanOrEqualTo(inv.get("quantity"), threshold));
                return cb.exists(lowSub);
            };
            case "LOW_OR_OUT" -> (root, query, cb) -> {
                Subquery<Integer> sub = query.subquery(Integer.class);
                Root<Inventory> inv = sub.from(Inventory.class);
                Join<Inventory, ProductVariant> variant = inv.join("variant");
                sub.select(cb.literal(1)).where(
                        cb.equal(variant.get("product"), root),
                        cb.isTrue(variant.get("active")),
                        cb.lessThanOrEqualTo(inv.get("quantity"), threshold));
                return cb.exists(sub);
            };
            default -> throw new IllegalArgumentException(
                    "stockFilter must be one of OUT_OF_STOCK, LOW_STOCK, LOW_OR_OUT, IN_STOCK");
        };
    }

    /**
     * RAG 검색(product.api#46)처럼 특정 id 목록을 관련도 순서 그대로 요약 조회할 때 쓴다.
     * {@code findAllById}는 순서를 보장하지 않으므로 입력 순서를 기준으로 재정렬한다.
     */
    public List<ProductSummaryResponse> getSummariesByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> deduped = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (deduped.isEmpty()) {
            return List.of();
        }
        Map<Long, Product> byId = productRepository.findAllById(deduped).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        // RAG 답변의 근거로 쓰인다 - 숨김 상품이 섞이면 공개 전 상품이 답변으로 새어 나간다.
        List<Product> orderedProducts = deduped.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .filter(Product::isPubliclyVisible)
                .toList();
        return toSummaries(orderedProducts);
    }

    /** 판매자 한 곳의 상품 전부(숨김 포함). 파트너 포털 전용 - 호출부가 sellerId 를 토큰에서 얻었어야 한다. */
    public List<ProductSummaryResponse> listSellerProducts(Long sellerId) {
        return toSummaries(productRepository.findBySellerIdOrderByIdDesc(sellerId));
    }

    /**
     * 파트너 "내 상품"의 한 쪽(partner.front#53). 판매자 조건은 여기서 항상 붙이고, 나머지 조건은 그 안에서만 좁힌다.
     *
     * @param q 상품명 또는 상품번호의 일부. {@code %}·{@code _} 는 글자 그대로 찾는다.
     * @param status null 이면 전 상태
     */
    public Page<ProductSummaryResponse> listSellerProductsPage(
            Long sellerId, String q, ProductStatus status, Specification<Product> filter, int page, int size) {
        Specification<Product> ownedBySeller = (root, query, cb) -> cb.equal(root.get("seller").get("id"), sellerId);
        Page<Product> found = productRepository.findAll(
                ownedBySeller
                        .and(matching(null, status))
                        .and(textContains(q, "name", "id"))
                        .and(filter)
                        .and(orderedBy(ProductSort.LATEST)),
                PageRequest.of(page, size));
        return new PageImpl<>(toSummaries(found.getContent()), found.getPageable(), found.getTotalElements());
    }

    private List<ProductSummaryResponse> toSummaries(List<Product> products) {
        if (products.isEmpty()) {
            return List.of();
        }

        List<Long> productIds = products.stream().map(Product::getId).toList();
        Map<Long, List<ProductVariant>> variantsByProduct = productVariantRepository.findByProductIdIn(productIds)
                .stream()
                .collect(Collectors.groupingBy(v -> v.getProduct().getId()));
        Map<Long, Integer> stockByVariant = stockByVariantId(variantsByProduct.values().stream()
                .flatMap(List::stream)
                .map(ProductVariant::getId)
                .toList());
        // 대표 오퍼도 variant·재고처럼 목록 전체에 대해 한 번만 조회한다 - 상품마다 조회하면
        // 상품 수만큼 쿼리가 나간다(product.api#72).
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

    // 단일 상품 조회만 Redis 캐싱 대상 (product:{id})
    @Cacheable(cacheNames = PRODUCT_CACHE, key = "#id")
    public ProductResponse getProduct(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + id));
        return toResponse(product);
    }

    @Transactional
    @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY }, allEntries = true)
    public ProductResponse createProduct(ProductCreateRequest request) {
        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> new NoSuchElementException("category not found: " + request.categoryId()));

        Product product = new Product();
        product.setCategory(category);
        product.setName(request.name());
        product.setDescription(request.description());
        // ratingAvg/reviewCount 는 ReviewStore.recalculateProductStats() 만 갱신하는 서버 소유 집계값이다.
        // 생성 시 요청 본문의 값을 무시해 가짜 평점 주입을 막는다(product.api#177).
        applyDisplayAttributes(product, request.listPrice(),
                request.shippingBadge(), request.freeShipping(), request.brand());
        // 판매자/노출상태는 생략 가능하다(product.api#29). admin.front 의 상품 등록 폼은 아직 이 두
        // 값을 보내지 않으므로, null 이면 지금까지의 동작(자사 판매 / 즉시 노출)을 그대로 유지한다 -
        // 필수로 만들면 폼을 고치기 전까지 상품 등록이 전부 깨진다.
        product.setSeller(resolveSeller(request.sellerId()));
        product.setStatus(request.status() != null ? ProductStatus.valueOf(request.status()) : ProductStatus.LIVE);
        addImages(product, request.imageUrls());

        Product saved = productRepository.save(product);

        ProductVariant defaultVariant = new ProductVariant(saved, null, request.price());
        productVariantRepository.save(defaultVariant);
        inventoryService.initialize(defaultVariant, request.stockQuantity());
        offerService.createFirstPartyOffer(saved, defaultVariant);

        return toResponse(saved);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PRODUCT_CACHE, key = "#id"),
            @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY },
                allEntries = true)
    })
    public ProductResponse updateProduct(Long id, ProductUpdateRequest request) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + id));
        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> new NoSuchElementException("category not found: " + request.categoryId()));

        product.setCategory(category);
        product.setName(request.name());
        product.setDescription(request.description());
        // ratingAvg/reviewCount 는 서버 소유 집계값이므로 수정 요청이 와도 기존 값을 보존한다(product.api#177).
        applyDisplayAttributes(product, request.listPrice(),
                request.shippingBadge(), freeShippingFor(id, request.freeShipping()), request.brand());
        // null 은 "안 보냈다"이지 "비우라"가 아니다 - 기존 값을 유지한다(product.api#47 과 같은 이유로,
        // 폼이 채우지 않은 필드가 조용히 초기화되면 안 된다).
        if (request.sellerId() != null) {
            product.setSeller(resolveSeller(request.sellerId()));
        }
        if (request.status() != null) {
            product.setStatus(ProductStatus.valueOf(request.status()));
        }

        product.getImages().clear();
        addImages(product, request.imageUrls());

        // request.price()/stockQuantity()는 ProductForm이 GET 응답의 대표값(활성 variant 중
        // 최저가 / 전 variant 재고 합계)을 그대로 채워 보낸 값이다. SKU가 1개뿐일 때는 그
        // 대표값이 곧 SKU 값과 같아 안전하지만, SKU가 2개 이상이면 이 요청으로 어느 SKU를
        // 덮어써야 하는지 알 수 없다 - 과거에는 id가 가장 작은 variant를 임의로 덮어써서
        // 재고가 부풀고 가격이 뒤바뀌었다(product.api#47). SKU별 가격/재고는 반드시
        // VariantManager의 PUT /variants/{variantId} 경로로만 바꾼다.
        List<ProductVariant> activeVariants = productVariantRepository.findByProductId(id).stream()
                .filter(ProductVariant::isActive)
                .toList();
        if (activeVariants.size() == 1) {
            ProductVariant only = activeVariants.get(0);
            only.setPrice(request.price());
            inventoryService.adjustTo(only, request.stockQuantity());
            offerService.syncSellerOfferPrice(product, only);
        }

        return toResponse(product);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PRODUCT_CACHE, key = "#id"),
            @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY },
                allEntries = true)
    })
    public void deleteProduct(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + id));
        // inventory_transactions는 DB cascade 대상이 아니라 먼저 애플리케이션에서 정리해야
        // 이어지는 product -> variants -> inventories cascade 삭제가 FK 위반 없이 끝난다.
        productVariantRepository.findByProductId(id)
                .forEach(v -> inventoryService.deleteForVariant(v.getId()));
        productRepository.delete(product);
    }

    @Transactional
    public OptionResponse createOption(Long productId, CreateOptionRequest request) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + productId));
        ProductOption option = new ProductOption(product, request.name());
        productOptionRepository.save(option);
        return toOptionResponse(option);
    }

    @Transactional
    public OptionValueResponse addOptionValue(Long productId, Long optionId, CreateOptionValueRequest request) {
        ProductOption option = findOptionOrThrow(productId, optionId);
        ProductOptionValue value = new ProductOptionValue(option, request.value());
        productOptionValueRepository.save(value);
        return new OptionValueResponse(value.getId(), value.getValue());
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PRODUCT_CACHE, key = "#productId"),
            @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY },
                allEntries = true)
    })
    public VariantResponse createVariant(Long productId, CreateVariantRequest request) {
        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new NoSuchElementException("product not found: " + productId));

        ProductVariant variant = new ProductVariant(product, request.sku(), request.price());
        if (request.optionValueIds() != null && !request.optionValueIds().isEmpty()) {
            variant.getOptionValues().addAll(productOptionValueRepository.findAllById(request.optionValueIds()));
            // createProduct는 옵션 없는 기본 variant를 항상 하나 만든다. 이후 옵션 기반 SKU를
            // 처음 추가하는 시점에는 그 기본 variant가 더 이상 팔 수 있는 조합이 아니다 -
            // 매장에서는 안 보이는데(product.front는 옵션 매칭 variant만 노출) 대표가/총재고
            // 계산에는 계속 잡혀서 재고가 부풀어 보였다(product.api#47). 비활성화해서 제외한다.
            deactivateOptionlessVariants(productId);
        }
        productVariantRepository.save(variant);
        inventoryService.initialize(variant, request.stockQuantity());
        offerService.createFirstPartyOffer(product, variant);

        return toVariantResponse(variant, request.stockQuantity());
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PRODUCT_CACHE, key = "#productId"),
            @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY },
                allEntries = true)
    })
    public VariantResponse updateVariant(Long productId, Long variantId, UpdateVariantRequest request) {
        ProductVariant variant = findVariantOrThrow(productId, variantId);
        variant.setSku(request.sku());
        variant.setPrice(request.price());
        variant.setActive(request.active());
        inventoryService.adjustTo(variant, request.stockQuantity());
        // 쇼핑몰 대표가는 오퍼 가격에서 나온다 - SKU 만 바꾸면 화면 가격이 그대로다(product.api#77).
        offerService.syncSellerOfferPrice(variant.getProduct(), variant);
        return toVariantResponse(variant, request.stockQuantity());
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PRODUCT_CACHE, key = "#productId"),
            @CacheEvict(cacheNames = { CacheNames.MAIN_BEST, CacheNames.MAIN_NEW, CacheNames.MAIN_BY_CATEGORY },
                allEntries = true)
    })
    public void deleteVariant(Long productId, Long variantId) {
        ProductVariant variant = findVariantOrThrow(productId, variantId);
        inventoryService.deleteForVariant(variantId);
        productVariantRepository.delete(variant);
    }

    public List<VariantResponse> listVariants(Long productId) {
        List<ProductVariant> variants = productVariantRepository.findByProductId(productId);
        Map<Long, Integer> stock = stockByVariantId(variants.stream().map(ProductVariant::getId).toList());
        return variants.stream().map(v -> toVariantResponse(v, stock.getOrDefault(v.getId(), 0))).toList();
    }

    /**
     * variantId만으로 상품/가격을 확정해 돌려준다. 존재하지 않는 id는 결과에서 빠지므로
     * 호출자가 요청한 개수와 대조해 누락을 판정해야 한다.
     */
    public List<VariantResolveResponse> resolveVariants(Collection<Long> variantIds) {
        if (variantIds == null || variantIds.isEmpty()) {
            return List.of();
        }
        List<ProductVariant> variants = productVariantRepository.findAllByIdWithProduct(variantIds);
        List<Long> productIds = variants.stream().map(v -> v.getProduct().getId()).distinct().toList();
        Map<Long, ProductPolicy> policies = purchaseRules.policiesOf(productIds);
        Set<Long> suspended = purchaseRules.saleSuspendedOf(productIds);
        return variants.stream()
                .map(v -> {
                    ProductPolicy policy = policies.get(v.getProduct().getId());
                    return new VariantResolveResponse(
                            v.getId(),
                            v.getProduct().getId(),
                            v.getProduct().getName(),
                            v.getPrice(),
                            // order.api 는 active=false 를 주문 불가로 거부한다. 숨김 상품(product.api#74)과
                            // 판매 기간 밖(product.api#97)·판매자 정지·해지(product.api#100)도 같은 이유로 주문되면
                            // 안 된다. 판정은 PurchaseRules 한 곳에 있다 - offers/resolve 가 같은 식을 써야 하기
                            // 때문이다(product.api#108).
                            purchaseRules.purchasable(v, policy, suspended),
                            purchaseRules.maxPurchaseQuantity(policy));
                })
                .toList();
    }


    /**
     * 판매 정책에 배송비 정책이 있으면 무료배송 표시는 거기서 파생한다(product.api#79, admin.front#56) —
     * 기본 정보 폼의 값으로 덮으면 "정책은 무료, 배지는 유료"처럼 둘이 어긋난다. 관리자·파트너 수정이
     * 모두 이 경로를 지난다. 정책이 없거나 배송비 정책이 비어 있을 때만 요청 값을 쓴다.
     */
    private boolean freeShippingFor(Long productId, boolean requested) {
        ProductPolicy policy = purchaseRules.policiesOf(List.of(productId)).get(productId);
        if (policy == null || policy.getShippingFeeType() == null) {
            return requested;
        }
        return policy.getShippingFeeType() == ShippingFeeType.FREE;
    }

    private ProductOption findOptionOrThrow(Long productId, Long optionId) {
        return productOptionRepository.findById(optionId)
                .filter(o -> o.getProduct().getId().equals(productId))
                .orElseThrow(() -> new NoSuchElementException("option not found: " + optionId));
    }

    private ProductVariant findVariantOrThrow(Long productId, Long variantId) {
        return productVariantRepository.findById(variantId)
                .filter(v -> v.getProduct().getId().equals(productId))
                .orElseThrow(() -> new NoSuchElementException("variant not found: " + variantId));
    }

    private void deactivateOptionlessVariants(Long productId) {
        productVariantRepository.findByProductId(productId).stream()
                .filter(ProductVariant::isActive)
                .filter(v -> v.getOptionValues().isEmpty())
                .forEach(v -> v.setActive(false));
    }

    private void addImages(Product product, List<String> imageUrls) {
        if (imageUrls == null) {
            return;
        }
        short order = 0;
        for (String url : imageUrls) {
            ProductImage image = new ProductImage();
            image.setImageUrl(url);
            image.setSortOrder(order++);
            product.addImage(image);
        }
    }

    private Map<Long, Integer> stockByVariantId(List<Long> variantIds) {
        if (variantIds.isEmpty()) {
            return Map.of();
        }
        return inventoryRepository.findByVariantIdIn(variantIds).stream()
                .collect(Collectors.toMap(inv -> inv.getVariant().getId(), Inventory::getQuantity));
    }

    // 대표가는 이제 variant.price 가 아니라 대표 오퍼의 가격이다(product.api#31).
    // V17 백필과 createFirstPartyOffer 로 모든 variant 에 오퍼가 있으므로 값은 전환 전과 같다.
    private BigDecimal representativePrice(List<ProductVariant> variants) {
        return offerService.representativePrice(variants);
    }

    private int totalStock(List<ProductVariant> variants, Map<Long, Integer> stockByVariant) {
        return variants.stream()
                .filter(ProductVariant::isActive)
                .mapToInt(v -> stockByVariant.getOrDefault(v.getId(), 0))
                .sum();
    }

    private ProductResponse toResponse(Product product) {
        List<ProductImageResponse> images = product.getImages().stream()
                .map(i -> new ProductImageResponse(i.getId(), i.getImageUrl(), i.getSortOrder()))
                .toList();

        List<ProductVariant> variants = productVariantRepository.findByProductId(product.getId());
        Map<Long, Integer> stock = stockByVariantId(variants.stream().map(ProductVariant::getId).toList());
        List<VariantResponse> variantResponses = variants.stream()
                .map(v -> toVariantResponse(v, stock.getOrDefault(v.getId(), 0)))
                .toList();

        List<OptionResponse> optionResponses = product.getOptions().stream()
                .map(this::toOptionResponse)
                .toList();

        return new ProductResponse(
                product.getId(),
                toCategoryResponse(product.getCategory()),
                product.getName(),
                product.getDescription(),
                representativePrice(variants),
                totalStock(variants, stock),
                images,
                optionResponses,
                variantResponses,
                product.getCreatedAt(),
                product.getUpdatedAt(),
                product.getListPrice(),
                product.getRatingAvg(),
                product.getReviewCount(),
                product.getShippingBadge(),
                product.isFreeShipping(),
                product.getBrand(),
                product.getSeller().getId(),
                product.getSeller().getName(),
                product.getStatus().name(),
                product.isDemo());
    }

    /** sellerId 가 null 이면 자사 판매자로 본다. 존재하지 않는 id 면 조용히 넘기지 않고 실패시킨다. */
    private Seller resolveSeller(Long sellerId) {
        Long id = sellerId != null ? sellerId : FIRST_PARTY_SELLER_ID;
        return sellerRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("seller not found: " + id));
    }

    private void applyDisplayAttributes(Product product, BigDecimal listPrice,
            String shippingBadge, boolean freeShipping, String brand) {
        product.setListPrice(listPrice);
        product.setShippingBadge(shippingBadge);
        product.setFreeShipping(freeShipping);
        product.setBrand(brand);
    }

    private VariantResponse toVariantResponse(ProductVariant variant, int stockQuantity) {
        List<VariantOptionValueResponse> optionValues = variant.getOptionValues().stream()
                .map(ov -> new VariantOptionValueResponse(
                        ov.getOption().getId(), ov.getOption().getName(), ov.getId(), ov.getValue()))
                .toList();
        return new VariantResponse(
                variant.getId(), variant.getSku(), variant.getPrice(), variant.isActive(), stockQuantity, optionValues);
    }

    private OptionResponse toOptionResponse(ProductOption option) {
        List<OptionValueResponse> values = option.getValues().stream()
                .map(v -> new OptionValueResponse(v.getId(), v.getValue()))
                .toList();
        return new OptionResponse(option.getId(), option.getName(), values);
    }

    private CategoryResponse toCategoryResponse(Category category) {
        Long parentId = category.getParent() != null ? category.getParent().getId() : null;
        return new CategoryResponse(category.getId(), category.getName(), parentId, category.getSortOrder());
    }
}