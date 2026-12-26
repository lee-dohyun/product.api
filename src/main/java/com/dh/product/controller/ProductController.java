package com.dh.product.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.HiddenProductAccess;
import com.dh.product.domain.ProductStatus;
import com.dh.product.dto.ProductDtos.ProductCreateRequest;
import com.dh.product.dto.ProductDtos.ProductManagementSummary;
import com.dh.product.dto.PolicyDtos.ProductPolicyRequest;
import com.dh.product.dto.PolicyDtos.ProductPolicyResponse;
import com.dh.product.dto.SellerDtos.PublicSellerInfo;
import com.dh.product.dto.ProductDtos.ProductResponse;
import com.dh.product.dto.ProductDtos.ProductSummaryResponse;
import com.dh.product.dto.ProductDtos.ProductUpdateRequest;
import com.dh.product.service.ProductListCondition;
import com.dh.product.service.ProductPolicyService;
import com.dh.product.service.ProductService;
import com.dh.product.service.ProductSort;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/products")
public class ProductController {

    static final String TOTAL_COUNT_HEADER = "X-Total-Count";
    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;
    static final int MAX_RELATED_SIZE = 20;
    static final int MAX_BATCH_SUMMARIES = 50;

    private final ProductService productService;
    private final HiddenProductAccess hiddenProductAccess;
    private final ProductPolicyService productPolicyService;
    private final AdminAuditLogger adminAuditLogger;

    public ProductController(ProductService productService, HiddenProductAccess hiddenProductAccess,
            ProductPolicyService productPolicyService, AdminAuditLogger adminAuditLogger) {
        this.productService = productService;
        this.hiddenProductAccess = hiddenProductAccess;
        this.productPolicyService = productPolicyService;
        this.adminAuditLogger = adminAuditLogger;
    }

    /**
     * 공개 목록은 LIVE 만 준다(product.api#74). 관리자 화면(admin.front)이 staff 토큰을 실어 부르면
     * 임시저장·검수 중·판매중지 상품까지 전부 준다.
     *
     * <p>{@code sort}(latest 기본·price_asc·price_desc·rating_desc), {@code minPrice}·{@code maxPrice}(대표가, 포함),
     * {@code inStock=true}(재고 있는 상품만), {@code excludeDemo=true}(데모 시드 상품 제외, gateway#447)로 좁힌다(gateway#413).
     * {@code q} 는 상품명·브랜드 검색이다. 잘못된 값은 400.
     *
     * <p>한 쪽만 돌려주고, 조건에 맞는 전체 개수를 {@code X-Total-Count} 헤더에
     * 싣는다(product.api#107). {@code page}·{@code size} 를 생략하면 기본값({@code page=0, size=20})을
     * 적용해 무파라미터 전량 덤프를 막는다(product.api#141). 응답 본문은 배열이다.
     */
    @GetMapping
    public ResponseEntity<List<ProductSummaryResponse>> list(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Long minPrice,
            @RequestParam(required = false) Long maxPrice,
            @RequestParam(defaultValue = "false") boolean inStock,
            @RequestParam(required = false) Boolean freeShipping,
            @RequestParam(required = false) BigDecimal minRating,
            @RequestParam(required = false) String brand,
            @RequestParam(defaultValue = "false") boolean excludeDemo,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            HttpServletRequest request) {
        ProductListCondition condition = condition(
                categoryId, q, sort, minPrice, maxPrice, inStock, freeShipping, minRating, brand, excludeDemo);
        boolean includeHidden = hiddenProductAccess.canSeeHidden(request);
        PageRequest paging = paging(page, size);
        return withTotalCount(productService.listProductsPage(
                condition, includeHidden, paging.getPageNumber(), paging.getPageSize()));
    }

    /** 모르는 정렬값, 음수 가격, 하한이 상한보다 큰 범위, 0~5 밖 최소 평점은 400. */
    private static ProductListCondition condition(Long categoryId, String q, String sort, Long minPrice,
            Long maxPrice, boolean inStock, Boolean freeShipping, BigDecimal minRating, String brand,
            boolean excludeDemo) {
        ProductSort productSort = sort == null || sort.isBlank() ? ProductSort.LATEST
                : ProductSort.fromParam(sort).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "sort must be one of latest, price_asc, price_desc, rating_desc, review_count_desc, discount_desc"));
        boolean negative = (minPrice != null && minPrice < 0) || (maxPrice != null && maxPrice < 0);
        if (negative || (minPrice != null && maxPrice != null && minPrice > maxPrice)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "minPrice and maxPrice must be >= 0 and minPrice <= maxPrice");
        }
        if (minRating != null
                && (minRating.compareTo(BigDecimal.ZERO) < 0 || minRating.compareTo(BigDecimal.valueOf(5)) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minRating must be between 0 and 5");
        }
        String normalizedBrand = brand != null && !brand.isBlank() ? brand.trim() : null;
        return new ProductListCondition(
                categoryId, q, minPrice, maxPrice, inStock, productSort, freeShipping, minRating, normalizedBrand,
                excludeDemo);
    }

    /** 생략하면 기본값, 범위를 벗어나면 400. */
    private static PageRequest paging(Integer page, Integer size) {
        int pageNumber = page != null ? page : 0;
        int pageSize = size != null ? size : DEFAULT_PAGE_SIZE;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        return PageRequest.of(pageNumber, pageSize);
    }

    private static <T> ResponseEntity<List<T>> withTotalCount(Page<T> result) {
        return ResponseEntity.ok()
                .header(TOTAL_COUNT_HEADER, String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    /**
     * 관리자 상품 목록 - 상태·판매자 포함(admin.front#50). 직원(PRODUCT_MANAGER) 전용이고, 아니면 404 로
     * 경로의 존재 자체를 숨긴다. GET 이라 AdminAuthInterceptor 가 검사하지 않으므로 여기서 판정한다.
     * 리터럴 경로라 아래 {@code /{id}} 보다 우선 매칭된다.
     *
     * <p>쪽 나누기와 {@code X-Total-Count} 는 공개 목록과 같다(product.api#160). {@code q} 는 이름 검색.
     */
    @GetMapping("/manage")
    public ResponseEntity<List<ProductManagementSummary>> manage(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String stockFilter,
            @RequestParam(defaultValue = "5") int lowStockThreshold,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            HttpServletRequest request) {
        if (!hiddenProductAccess.canSeeHidden(request)) {
            throw new NoSuchElementException("not found");
        }
        if (lowStockThreshold < 1 || lowStockThreshold > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "lowStockThreshold must be between 1 and 100");
        }
        if (stockFilter != null && !stockFilter.isBlank()
                && !List.of("OUT_OF_STOCK", "LOW_STOCK", "LOW_OR_OUT", "IN_STOCK")
                        .contains(stockFilter.trim().toUpperCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "stockFilter must be one of OUT_OF_STOCK, LOW_STOCK, LOW_OR_OUT, IN_STOCK");
        }
        PageRequest paging = paging(page, size);
        return withTotalCount(productService.listForManagement(
                status != null && !status.isBlank() ? ProductStatus.valueOf(status) : null,
                q, stockFilter, lowStockThreshold,
                paging.getPageNumber(), paging.getPageSize()));
    }

    /**
     * 여러 상품을 입력 순서 그대로(중복 제거, LIVE 한정) 배치 요약 조회한다(product.api#177).
     * 최근 본 상품·찜·추천 카드 묶음 조회에서 N 번 단건 호출을 대체한다. 최대 50개 ID.
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @GetMapping("/summaries")
    public List<ProductSummaryResponse> summaries(@RequestParam(required = false) List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> deduped = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (deduped.size() > MAX_BATCH_SUMMARIES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "ids must contain at most " + MAX_BATCH_SUMMARIES + " unique items");
        }
        return productService.getSummariesByIds(deduped);
    }

    /**
     * 캐시(product:{id})에는 상태와 무관하게 들어가고 노출 판정은 캐시 뒤에서 한다 - 캐시 키를
     * 호출자별로 나누지 않기 위해서다.
     */
    @GetMapping("/{id}")
    public ProductResponse get(@PathVariable Long id, HttpServletRequest request) {
        ProductResponse product = productService.getProduct(id);
        hiddenProductAccess.requireVisible(id, product.status(), request);
        return product;
    }

    /**
     * 같은 카테고리의 연관 LIVE 상품 목록을 결정적 순서로 반환한다(product.api#177).
     * 기준 상품이 존재하지 않거나 비공개면 비직원에게 404 를 반환한다.
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @GetMapping("/{id}/related")
    public List<ProductSummaryResponse> related(
            @PathVariable Long id,
            @RequestParam(defaultValue = "8") int size,
            HttpServletRequest request) {
        ProductResponse base = productService.getProduct(id);
        hiddenProductAccess.requireVisible(id, base.status(), request);
        int safeSize = Math.max(1, Math.min(size, MAX_RELATED_SIZE));
        Long categoryId = base.category() != null ? base.category().id() : null;
        return productService.getRelatedProducts(id, categoryId, safeSize);
    }

    /**
     * 상품 상세의 판매자 정보(product.front#36). 상품과 같은 노출 규칙 — 비공개 상품이면 비직원에게 404.
     * 상태는 캐시된 단건 조회에서 읽고, 판매자 정보는 캐시하지 않는다(판매자가 정보를 고치면 바로 반영).
     */
    @GetMapping("/{id}/seller")
    public PublicSellerInfo seller(@PathVariable Long id, HttpServletRequest request) {
        hiddenProductAccess.requireVisible(id, productService.getProduct(id).status(), request);
        return productService.publicSellerInfoOf(id);
    }

    /**
     * 상품 판매 정책 공개 조회(product.api#79) — 배송비·반품비·출고일은 청약 전 제공 정보다.
     * 상품과 같은 노출 규칙(비공개면 비직원 404).
     */
    @GetMapping("/{id}/policy")
    public ProductPolicyResponse policy(@PathVariable Long id, HttpServletRequest request) {
        hiddenProductAccess.requireVisible(id, productService.getProduct(id).status(), request);
        return productPolicyService.get(id);
    }

    /**
     * 관리자 판매 정책 전체 교체(admin.front#53). 파트너 API(/api/partner/.../policy)와 달리 판매 중 상품도
     * 고칠 수 있다 — 직원 권한이고, 관리자 등록(1P) 상품은 검수를 거치지 않는다. 인증·역할(PRODUCT_MANAGER)은
     * AdminAuthInterceptor 가 /api/products/** 의 non-GET 에 건다. 모순된 입력은 400(ProductPolicyService).
     */
    @PutMapping("/{id}/policy")
    public ProductPolicyResponse replacePolicy(
            @PathVariable Long id, @Valid @RequestBody ProductPolicyRequest request, HttpServletRequest httpRequest) {
        ProductPolicyResponse response = productPolicyService.replace(id, request);
        adminAuditLogger.record(admin(httpRequest), "PRODUCT_POLICY_UPDATE", "PRODUCT", String.valueOf(id), "updated");
        return response;
    }

    @PostMapping
    public ResponseEntity<ProductResponse> create(
            @Valid @RequestBody ProductCreateRequest request, HttpServletRequest httpRequest) {
        ProductResponse created = productService.createProduct(request);
        adminAuditLogger.record(admin(httpRequest), "PRODUCT_CREATE", "PRODUCT", String.valueOf(created.id()),
                "status=" + created.status() + ", categoryId=" + request.categoryId());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{id}")
    public ProductResponse update(
            @PathVariable Long id, @Valid @RequestBody ProductUpdateRequest request, HttpServletRequest httpRequest) {
        ProductResponse updated = productService.updateProduct(id, request);
        adminAuditLogger.record(admin(httpRequest), "PRODUCT_UPDATE", "PRODUCT", String.valueOf(id),
                "status=" + updated.status() + ", categoryId=" + request.categoryId());
        return updated;
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest httpRequest) {
        productService.deleteProduct(id);
        adminAuditLogger.record(admin(httpRequest), "PRODUCT_DELETE", "PRODUCT", String.valueOf(id), "deleted");
        return ResponseEntity.noContent().build();
    }

    private static AdminPrincipal admin(HttpServletRequest request) {
        return (AdminPrincipal) request.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
    }
}
