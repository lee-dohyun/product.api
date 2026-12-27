package com.dh.product.controller;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.PartnerAuthInterceptor;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.dto.PartnerDtos.PartnerOptionsRequest;
import com.dh.product.dto.PolicyDtos.ProductPolicyRequest;
import com.dh.product.dto.PolicyDtos.ProductPolicyResponse;
import com.dh.product.domain.ProductStatus;
import com.dh.product.dto.PartnerDtos.PartnerProductCount;
import com.dh.product.dto.PartnerDtos.PartnerProductRequest;
import com.dh.product.dto.PartnerDtos.PartnerStatusUpdateRequest;
import com.dh.product.dto.PartnerDtos.PartnerStockUpdateRequest;
import com.dh.product.dto.PartnerDtos.PartnerVariantRequest;
import com.dh.product.dto.ProductDtos.VariantResponse;
import com.dh.product.dto.PartnerDtos.PartnerProductSummary;
import com.dh.product.dto.ProductDtos.ProductResponse;
import com.dh.product.dto.SubmissionDtos.CategoryRequirementResponse;
import com.dh.product.dto.SubmissionDtos.ProductAttributeResponse;
import com.dh.product.dto.SubmissionDtos.ProductAttributeUpsertRequest;
import com.dh.product.dto.SubmissionDtos.SubmissionResponse;
import com.dh.product.dto.SubmissionDtos.SubmitAcceptedResponse;
import com.dh.product.service.partner.PartnerProductService;
import com.dh.product.service.submission.ProductAttributeService;
import com.dh.product.service.submission.ProductSubmissionService;
import com.dh.product.service.submission.SubmissionValidationPublisher;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 파트너 포털(partner.posselect.com) 전용 API(product.api#75). 인증은 {@link PartnerAuthInterceptor}.
 *
 * <p>경로에 판매자 id 를 받지 않는다 - 어느 판매자인지는 항상 토큰이 정한다.
 */
@RestController
@RequestMapping("/api/partner")
public class PartnerController {

    static final int MAX_PRODUCT_PAGE_SIZE = 50;

    private final PartnerProductService partnerProductService;
    private final ProductSubmissionService submissionService;
    private final SubmissionValidationPublisher validationPublisher;
    private final ProductAttributeService attributeService;
    private final AdminAuditLogger adminAuditLogger;

    public PartnerController(
            PartnerProductService partnerProductService,
            ProductSubmissionService submissionService,
            SubmissionValidationPublisher validationPublisher,
            ProductAttributeService attributeService,
            AdminAuditLogger adminAuditLogger) {
        this.partnerProductService = partnerProductService;
        this.submissionService = submissionService;
        this.validationPublisher = validationPublisher;
        this.attributeService = attributeService;
        this.adminAuditLogger = adminAuditLogger;
    }

    /**
     * 내 상품 목록. 본문은 늘 배열이다.
     *
     * <p>매개변수가 하나도 없으면 전체를 준다 - 이미 배포된 partner.front 가 그렇게 쓴다. 하나라도 있으면 한 쪽만
     * 주고, 조건에 맞는 전체 개수를 {@code X-Total-Count} 에 싣는다(partner.front#53).
     *
     * @param q 상품명 또는 상품번호의 일부
     * @param submissionStatus 최근 검수 상태(여러 개 가능). {@code NONE} 은 제출 이력 없음
     * @param size 최대 {@value #MAX_PRODUCT_PAGE_SIZE}. 범위를 벗어난 값은 파트너의 다른 목록처럼 범위 안으로 맞춘다
     */
    @GetMapping("/products")
    public ResponseEntity<List<PartnerProductSummary>> list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(required = false) List<String> submissionStatus,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            HttpServletRequest request) {
        Long sellerId = partner(request).sellerId();
        if (q == null && status == null && submissionStatus == null && page == null && size == null) {
            return ResponseEntity.ok(partnerProductService.list(sellerId));
        }
        int safeSize = size == null ? MAX_PRODUCT_PAGE_SIZE : Math.clamp(size, 1, MAX_PRODUCT_PAGE_SIZE);
        // 상한은 offset(page * size)이 int 를 넘어 500 이 나는 것을 막는다.
        int safePage = page == null ? 0 : Math.clamp(page, 0, Integer.MAX_VALUE / MAX_PRODUCT_PAGE_SIZE - 1);
        Page<PartnerProductSummary> result = partnerProductService.listPage(
                sellerId, q, status, submissionStatus, safePage, safeSize);
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    /** 상태별 내 상품 수(partner.front#53). 리터럴 경로라 아래 {@code /products/{id}} 보다 먼저 맞는다. */
    @GetMapping("/products/counts")
    public List<PartnerProductCount> counts(HttpServletRequest request) {
        return partnerProductService.countByStatus(partner(request).sellerId());
    }

    @GetMapping("/products/{id}")
    public ProductResponse get(@PathVariable Long id, HttpServletRequest request) {
        return partnerProductService.get(partner(request).sellerId(), id);
    }

    @PostMapping("/products")
    public ResponseEntity<ProductResponse> create(
            @Valid @RequestBody PartnerProductRequest body, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        ProductResponse created = partnerProductService.create(partner.sellerId(), body);
        adminAuditLogger.recordPartner(partner, "PARTNER_PRODUCT_CREATE", "PRODUCT", String.valueOf(created.id()),
                "sellerId=" + partner.sellerId() + ", status=" + created.status());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/products/{id}")
    public ProductResponse update(
            @PathVariable Long id, @Valid @RequestBody PartnerProductRequest body, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        ProductResponse updated = partnerProductService.update(partner.sellerId(), id, body);
        adminAuditLogger.recordPartner(partner, "PARTNER_PRODUCT_UPDATE", "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId() + ", status=" + updated.status());
        return updated;
    }

    /** 판매 정책(과세·KC·배송/반품·판매기간·구매수량, product.api#79). 없으면 빈 값들. */
    @GetMapping("/products/{id}/policy")
    public ProductPolicyResponse policy(@PathVariable Long id, HttpServletRequest request) {
        return partnerProductService.getPolicy(partner(request).sellerId(), id);
    }

    /** 판매 정책 전체 교체. 모순된 입력은 400, 검수 중·판매 중이면 409. */
    @PutMapping("/products/{id}/policy")
    public ProductPolicyResponse replacePolicy(
            @PathVariable Long id, @Valid @RequestBody ProductPolicyRequest body, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        ProductPolicyResponse response = partnerProductService.replacePolicy(partner.sellerId(), id, body);
        adminAuditLogger.recordPartner(partner, "PARTNER_PRODUCT_POLICY_UPDATE", "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId());
        return response;
    }

    /** 옵션 구성 — 모든 조합의 SKU 자동 생성(product.api#80). 이미 옵션이 있으면 409. */
    @PutMapping("/products/{id}/options")
    public ProductResponse configureOptions(
            @PathVariable Long id, @Valid @RequestBody PartnerOptionsRequest body, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        ProductResponse response = partnerProductService.configureOptions(partner.sellerId(), id, body);
        adminAuditLogger.recordPartner(partner, "PARTNER_PRODUCT_OPTIONS_CONFIGURE", "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId());
        return response;
    }

    /** SKU 한 개의 가격·재고·판매 여부. */
    @PutMapping("/products/{id}/variants/{variantId}")
    public VariantResponse updateVariant(
            @PathVariable Long id, @PathVariable Long variantId, @Valid @RequestBody PartnerVariantRequest body,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        VariantResponse response = partnerProductService.updateVariant(partner.sellerId(), id, variantId, body);
        adminAuditLogger.recordPartner(partner, "PARTNER_VARIANT_UPDATE", "VARIANT", String.valueOf(variantId),
                "sellerId=" + partner.sellerId() + ", productId=" + id);
        return response;
    }

    /** LIVE/PAUSED 상품의 SKU 재고 전용 수정(gateway#464). */
    @PatchMapping("/products/{id}/variants/{variantId}/stock")
    public VariantResponse updateStock(
            @PathVariable Long id,
            @PathVariable Long variantId,
            @Valid @RequestBody PartnerStockUpdateRequest body,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        VariantResponse response = partnerProductService.updateLiveStock(partner.sellerId(), id, variantId, body);
        adminAuditLogger.recordPartner(partner, "PARTNER_VARIANT_STOCK_UPDATE", "VARIANT", String.valueOf(variantId),
                "sellerId=" + partner.sellerId() + ", productId=" + id + ", stockQuantity=" + body.stockQuantity());
        return response;
    }

    /** LIVE <-> PAUSED 판매 상태 전환(gateway#464). */
    @PatchMapping("/products/{id}/status")
    public ProductResponse updateStatus(
            @PathVariable Long id,
            @Valid @RequestBody PartnerStatusUpdateRequest body,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        ProductResponse response = partnerProductService.updateLiveStatus(partner.sellerId(), id, body.status());
        String action = body.status() == com.dh.product.domain.ProductStatus.PAUSED
                ? "PARTNER_PRODUCT_PAUSE" : "PARTNER_PRODUCT_RESUME";
        adminAuditLogger.recordPartner(partner, action, "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId() + ", status=" + body.status());
        return response;
    }

    /** DRAFT 상품 삭제(검수 진행 중이면 409, gateway#464). */
    @DeleteMapping("/products/{id}")
    public ResponseEntity<Void> deleteDraft(@PathVariable Long id, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        partnerProductService.deleteDraft(partner.sellerId(), id);
        adminAuditLogger.recordPartner(partner, "PARTNER_PRODUCT_DELETE", "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId());
        return ResponseEntity.noContent().build();
    }

    /** 카테고리가 요구하는 고시 항목. 공개 경로(/api/categories/{id}/requirement)와 같은 값 - 포털이 한 호스트로만 부르게. */
    @GetMapping("/categories/{categoryId}/requirement")
    public CategoryRequirementResponse requirement(@PathVariable Long categoryId) {
        return attributeService.getRequirement(categoryId);
    }

    @GetMapping("/products/{id}/attributes")
    public List<ProductAttributeResponse> attributes(@PathVariable Long id, HttpServletRequest request) {
        return partnerProductService.listAttributes(partner(request).sellerId(), id);
    }

    @PutMapping("/products/{id}/attributes")
    public List<ProductAttributeResponse> replaceAttributes(
            @PathVariable Long id, @Valid @RequestBody ProductAttributeUpsertRequest body,
            HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        List<ProductAttributeResponse> response = partnerProductService.replaceAttributes(
                partner.sellerId(), id, body.attributes());
        adminAuditLogger.recordPartner(partner, "PARTNER_ATTRIBUTES_UPDATE", "PRODUCT", String.valueOf(id),
                "sellerId=" + partner.sellerId() + ", count=" + response.size());
        return response;
    }

    /** 검수 제출(처음이면 제출, 보완 요청 상태면 재제출). 202 + 제출 id - 결과는 GET 으로 조회한다. */
    @PostMapping("/products/{id}/submission")
    public ResponseEntity<SubmitAcceptedResponse> submit(@PathVariable Long id, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        Long submissionId = partnerProductService.submit(partner.sellerId(), id, partner.actor());
        // 커밋 이후에 검증을 의뢰한다 - submit() 의 트랜잭션이 끝난 뒤다(ProductSubmissionService#submit 주석).
        validationPublisher.publish(submissionId);
        String status = submissionService.get(submissionId).getStatus().name();
        adminAuditLogger.recordPartner(partner, "PARTNER_SUBMISSION_SUBMIT", "SUBMISSION", String.valueOf(submissionId),
                "sellerId=" + partner.sellerId() + ", productId=" + id + ", status=" + status);
        return ResponseEntity.accepted().body(new SubmitAcceptedResponse(submissionId, status));
    }

    /** 가장 최근 검수 결과 + 입력칸별 이슈. 응답 조립 규칙은 PartnerProductService#latestSubmission. */
    @GetMapping("/products/{id}/submission")
    public SubmissionResponse latestSubmission(@PathVariable Long id, HttpServletRequest request) {
        PartnerPrincipal partner = partner(request);
        return partnerProductService.latestSubmission(partner.sellerId(), id, partner.actor());
    }

    private static PartnerPrincipal partner(HttpServletRequest request) {
        return (PartnerPrincipal) request.getAttribute(PartnerAuthInterceptor.PRINCIPAL_ATTRIBUTE);
    }
}
