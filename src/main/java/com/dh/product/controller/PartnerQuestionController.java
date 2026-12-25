package com.dh.product.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.PartnerAuthInterceptor;
import com.dh.product.config.PartnerPrincipal;
import com.dh.product.dto.ProductQuestionDtos.AnswerQuestionRequest;
import com.dh.product.dto.ProductQuestionDtos.PartnerQuestionResponse;
import com.dh.product.service.qna.ProductQuestionService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 파트너(판매자) 전용 상품 Q&amp;A API (gateway#461).
 *
 * <p>{@link PartnerAuthInterceptor} 가 {@code partner} realm 토큰과 판매자 상태를 검증한다.
 */
@RestController
@RequestMapping("/api/partner/questions")
public class PartnerQuestionController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ProductQuestionService questionService;

    public PartnerQuestionController(ProductQuestionService questionService) {
        this.questionService = questionService;
    }

    @GetMapping
    public ResponseEntity<List<PartnerQuestionResponse>> list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest httpRequest) {
        PartnerPrincipal partner = (PartnerPrincipal) httpRequest
                .getAttribute(PartnerAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        Page<PartnerQuestionResponse> result = questionService.listForPartner(
                partner.sellerId(), status, PageRequest.of(safePage, safeSize));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @PutMapping("/{publicId}/answer")
    public ResponseEntity<PartnerQuestionResponse> answer(
            @PathVariable UUID publicId,
            @RequestBody(required = false) AnswerQuestionRequest request,
            HttpServletRequest httpRequest) {
        PartnerPrincipal partner = (PartnerPrincipal) httpRequest
                .getAttribute(PartnerAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        return ResponseEntity.ok(questionService.answerByPartner(publicId, request, partner));
    }
}
