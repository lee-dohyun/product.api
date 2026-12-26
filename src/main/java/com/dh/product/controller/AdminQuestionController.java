package com.dh.product.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.dto.ProductQuestionDtos.AdminQuestionResponse;
import com.dh.product.dto.ProductQuestionDtos.AnswerQuestionRequest;
import com.dh.product.service.qna.ProductQuestionService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 상품 Q&amp;A 관리 API (gateway#461).
 *
 * <p>{@link AdminAuthInterceptor} 가 {@code PRODUCT_MANAGER} / {@code SYSTEM_ADMIN} 역할을 검증한다.
 */
@RestController
@RequestMapping("/api/admin/questions")
public class AdminQuestionController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ProductQuestionService questionService;

    public AdminQuestionController(ProductQuestionService questionService) {
        this.questionService = questionService;
    }

    @GetMapping
    public ResponseEntity<List<AdminQuestionResponse>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long productId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        Page<AdminQuestionResponse> result = questionService.listForAdmin(
                status, productId, PageRequest.of(safePage, safeSize));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @PutMapping("/{publicId}/answer")
    public ResponseEntity<AdminQuestionResponse> answer(
            @PathVariable UUID publicId,
            @RequestBody(required = false) AnswerQuestionRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = (AdminPrincipal) httpRequest.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        return ResponseEntity.ok(questionService.answerByAdmin(publicId, request, admin));
    }

    @DeleteMapping("/{publicId}")
    public ResponseEntity<Void> delete(
            @PathVariable UUID publicId,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = (AdminPrincipal) httpRequest.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        questionService.deleteByAdmin(publicId, admin);
        return ResponseEntity.noContent().build();
    }
}
