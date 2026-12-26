package com.dh.product.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.cache.test.autoconfigure.AutoConfigureCache;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.dh.product.config.HiddenProductAccess;
import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminJwtVerifier;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.PartnerJwtVerifier;
import com.dh.product.dto.ProductDtos.CategoryResponse;
import com.dh.product.repository.SellerRepository;
import com.dh.product.service.CategoryService;

/**
 * 카테고리 쓰기(POST/PUT/DELETE) 경로의 관리자 감사 로그 기록 검증(product.api#177).
 *
 * @author lee-dohyun
 * @since 2026-12-25
 * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
 */
@AutoConfigureCache
@WebMvcTest(CategoryController.class)
class CategoryControllerAuditTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CategoryService categoryService;

    @MockitoBean
    private HiddenProductAccess hiddenProductAccess;

    @MockitoBean
    private AdminAuditLogger adminAuditLogger;

    @MockitoBean
    private AdminJwtVerifier adminJwtVerifier;

    @MockitoBean
    private PartnerJwtVerifier partnerJwtVerifier;

    @MockitoBean
    private SellerRepository sellerRepository;

    @Test
    void createUpdateAndDeleteRecordAuditLogs() throws Exception {
        AdminPrincipal admin = new AdminPrincipal("staff-pm-1", "pm@posselect.com", Set.of("PRODUCT_MANAGER"));
        given(adminJwtVerifier.verify("pm-token")).willReturn(admin);
        given(categoryService.create(eq(1L), any()))
                .willReturn(new CategoryResponse(42L, "신규카테고리", null, (short) 1));
        given(categoryService.update(eq(42L), any()))
                .willReturn(new CategoryResponse(42L, "수정카테고리", null, (short) 2));

        mockMvc.perform(post("/api/categories")
                        .header("Authorization", "Bearer pm-token")
                        .header("X-Channel", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"신규카테고리\"}"))
                .andExpect(status().isCreated());
        verify(adminAuditLogger).record(
                eq(admin), eq("CATEGORY_CREATE"), eq("CATEGORY"), eq("42"), contains("신규카테고리"));

        mockMvc.perform(put("/api/categories/42")
                        .header("Authorization", "Bearer pm-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"수정카테고리\",\"sortOrder\":2}"))
                .andExpect(status().isOk());
        verify(adminAuditLogger).record(
                eq(admin), eq("CATEGORY_UPDATE"), eq("CATEGORY"), eq("42"), contains("수정카테고리"));

        mockMvc.perform(delete("/api/categories/42")
                        .header("Authorization", "Bearer pm-token"))
                .andExpect(status().isNoContent());
        verify(adminAuditLogger).record(
                eq(admin), eq("CATEGORY_DELETE"), eq("CATEGORY"), eq("42"), eq("deleted"));
    }

    /** gateway#447 - 숨긴 카테고리가 든 관리자 응답이 공용 캐시에 남으면 고객에게 그대로 나간다. */
    @Test
    void hiddenCategoriesOnlyForProductManagerAndNeverCached() throws Exception {
        org.mockito.BDDMockito.given(categoryService.list(1L)).willReturn(java.util.List.of());
        org.mockito.BDDMockito.given(categoryService.listIncludingHidden(1L)).willReturn(java.util.List.of(
                new com.dh.product.dto.ProductDtos.CategoryResponse(7L, "숨김", null, (short) 1)));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/categories"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.length()").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "max-age=300, public"));

        org.mockito.BDDMockito.given(hiddenProductAccess.canSeeHidden(org.mockito.ArgumentMatchers.any())).willReturn(true);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/categories"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].name").value("숨김"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "no-store"));
    }
}
