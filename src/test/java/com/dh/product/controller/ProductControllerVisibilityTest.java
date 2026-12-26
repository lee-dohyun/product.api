package com.dh.product.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import com.dh.product.config.AdminJwtVerifier;
import com.dh.product.config.HiddenProductAccess;
import com.dh.product.domain.ProductStatus;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.dto.ProductDtos.ProductResponse;
import com.dh.product.service.ProductListCondition;
import com.dh.product.service.ProductService;

/**
 * product.api#74 - 상품 단건 조회는 LIVE 가 아니면 비직원에게 404 다.
 * 404 인 이유: 403 은 "그 id 에 상품이 있다"는 사실을 노출한다(캐논 §보안).
 */
@ExtendWith(MockitoExtension.class)
class ProductControllerVisibilityTest {

    @Mock
    private ProductService productService;
    @Mock
    private AdminJwtVerifier verifier;
    @Mock
    private com.dh.product.service.ProductPolicyService productPolicyService;
    @Mock
    private com.dh.product.audit.AdminAuditLogger adminAuditLogger;

    private ProductController controller;

    @BeforeEach
    void setUp() {
        controller = new ProductController(productService, new HiddenProductAccess(verifier, productService),
                productPolicyService, adminAuditLogger);
    }

    private static ProductResponse response(String status) {
        return new ProductResponse(7L, null, "p", null, null, 0, List.of(), List.of(), List.of(),
                null, null, null, null, 0, null, false, null, 1L, "포스셀렉트", status, false);
    }

    @Test
    void anonymousGetsNotFoundForDraft() {
        given(productService.getProduct(7L)).willReturn(response("DRAFT"));

        assertThatThrownBy(() -> controller.get(7L, new MockHttpServletRequest()))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void anonymousSeesLiveProduct() {
        given(productService.getProduct(7L)).willReturn(response("LIVE"));

        assertThat(controller.get(7L, new MockHttpServletRequest()).status()).isEqualTo("LIVE");
    }

    @Test
    void productManagerSeesDraft() {
        given(productService.getProduct(7L)).willReturn(response("DRAFT"));
        given(verifier.verify("token")).willReturn(new AdminPrincipal("pm@posselect.com", Set.of("PRODUCT_MANAGER")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer token");

        assertThat(controller.get(7L, request).status()).isEqualTo("DRAFT");
    }

    @Test
    void staffWithoutProductRoleDoesNotSeeDraft() {
        given(productService.getProduct(7L)).willReturn(response("DRAFT"));
        given(verifier.verify("token")).willReturn(new AdminPrincipal("om@posselect.com", Set.of("ORDER_MANAGER")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer token");

        assertThatThrownBy(() -> controller.get(7L, request)).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void listForProductManagerIncludesHidden() {
        given(verifier.verify("token")).willReturn(new AdminPrincipal("pm@posselect.com", Set.of("PRODUCT_MANAGER")));
        given(productService.listProductsPage(ProductListCondition.of(null, null), true, 0, ProductController.DEFAULT_PAGE_SIZE))
                .willReturn(new PageImpl<>(List.of(), PageRequest.of(0, ProductController.DEFAULT_PAGE_SIZE), 3));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer token");

        var response = controller.list(null, null, null, null, null, false, null, null, null, false, null, null, request);

        verify(productService).listProductsPage(ProductListCondition.of(null, null), true, 0, ProductController.DEFAULT_PAGE_SIZE);
        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("3");
    }

    @Test
    void anonymousListExcludesHidden() {
        given(productService.listProductsPage(ProductListCondition.of(null, null), false, 0, ProductController.DEFAULT_PAGE_SIZE))
                .willReturn(new PageImpl<>(List.of(), PageRequest.of(0, ProductController.DEFAULT_PAGE_SIZE), 129));

        var response = controller.list(null, null, null, null, null, false, null, null, null, false, null, null, new MockHttpServletRequest());

        verify(productService).listProductsPage(ProductListCondition.of(null, null), false, 0, ProductController.DEFAULT_PAGE_SIZE);
        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("129");
        assertThat(response.getBody()).isEmpty();
    }

    @Test
    void excludeDemoParameterPassesThroughToService() {
        ProductListCondition expected = new ProductListCondition(
                null, null, null, null, false, com.dh.product.service.ProductSort.LATEST, null, null, null, true);
        given(productService.listProductsPage(expected, false, 0, ProductController.DEFAULT_PAGE_SIZE))
                .willReturn(new PageImpl<>(List.of(), PageRequest.of(0, ProductController.DEFAULT_PAGE_SIZE), 0));

        var response = controller.list(null, null, null, null, null, false, null, null, null, true, null, null, new MockHttpServletRequest());

        verify(productService).listProductsPage(expected, false, 0, ProductController.DEFAULT_PAGE_SIZE);
        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("0");
    }

    /** product.api#107, #141 - page/size 를 주면 그 쪽만, 생략하면 기본값(0, 20)으로 주고 전체 개수는 헤더로. */
    @Test
    void pagedListReturnsTotalCountHeader() {
        given(productService.listProductsPage(ProductListCondition.of(null, null), false, 1, 20))
                .willReturn(new PageImpl<>(List.of(), PageRequest.of(1, 20), 45));

        var response = controller.list(null, null, null, null, null, false, null, null, null, false, 1, null, new MockHttpServletRequest());

        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("45");
        assertThat(response.getBody()).isEmpty();
    }

    @Test
    void pagedListAcceptsExplicitPageAndMaxSize() {
        given(productService.listProductsPage(ProductListCondition.of(null, null), false, 0, ProductController.MAX_PAGE_SIZE))
                .willReturn(new PageImpl<>(List.of(), PageRequest.of(0, ProductController.MAX_PAGE_SIZE), 129));

        var response = controller.list(null, null, null, null, null, false, null, null, null, false, 0, ProductController.MAX_PAGE_SIZE, new MockHttpServletRequest());

        verify(productService).listProductsPage(ProductListCondition.of(null, null), false, 0, ProductController.MAX_PAGE_SIZE);
        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("129");
    }

    @Test
    void pagedListRejectsOutOfRange() {
        for (Integer[] bad : new Integer[][] { { -1, 20 }, { 0, 0 }, { 0, 101 }, { -1, null }, { null, 0 }, { null, 101 } }) {
            assertThatThrownBy(() -> controller.list(null, null, null, null, null, false, null, null, null, false, bad[0], bad[1], new MockHttpServletRequest()))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
    }

    @Test
    void relatedOfDraftIsNotFoundForAnonymous() {
        given(productService.getProduct(7L)).willReturn(response("DRAFT"));

        assertThatThrownBy(() -> controller.related(7L, 8, new MockHttpServletRequest()))
                .isInstanceOf(NoSuchElementException.class);
        org.mockito.Mockito.verify(productService, org.mockito.Mockito.never())
                .getRelatedProducts(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void summariesRejectsMoreThanMaxIds() {
        List<Long> tooMany = java.util.stream.LongStream.rangeClosed(1, ProductController.MAX_BATCH_SUMMARIES + 1)
                .boxed()
                .toList();
        assertThatThrownBy(() -> controller.summaries(tooMany))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
    }

    /** admin.front#50 - 관리자 목록(판매자·상태 포함)은 직원 전용이다. 비직원에게는 존재 자체를 숨긴다(404). */
    @Test
    void manageListIsNotFoundForAnonymous() {
        assertThatThrownBy(() -> controller.manage(null, null, null, 5, null, null, new MockHttpServletRequest()))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void manageListForProductManagerPassesStatusFilter() {
        given(verifier.verify("token")).willReturn(new AdminPrincipal("pm@posselect.com", Set.of("PRODUCT_MANAGER")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer token");

        given(productService.listForManagement(ProductStatus.DRAFT, "컵", null, 5, 0, 20))
                .willReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(), org.springframework.data.domain.PageRequest.of(0, 20), 131));

        var response = controller.manage("DRAFT", "컵", null, 5, null, null, request);

        assertThat(response.getHeaders().getFirst("X-Total-Count")).isEqualTo("131");
        // product.api#160 - 한 번에 읽는 양의 상한. 넘으면 400.
        assertThatThrownBy(() -> controller.manage(null, null, null, 5, 0, 101, request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    /** product.front#36 - 비공개 상품의 판매자 정보도 비직원에게는 404 다. */
    @Test
    void sellerInfoOfDraftIsNotFoundForAnonymous() {
        given(productService.getProduct(7L)).willReturn(response("DRAFT"));

        assertThatThrownBy(() -> controller.seller(7L, new MockHttpServletRequest()))
                .isInstanceOf(NoSuchElementException.class);
        org.mockito.Mockito.verify(productService, org.mockito.Mockito.never()).publicSellerInfoOf(7L);
    }
}
