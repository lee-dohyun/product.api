package com.dh.product.controller;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.config.HiddenProductAccess;
import com.dh.product.dto.ProductQuestionDtos.CreateQuestionRequest;
import com.dh.product.dto.ProductQuestionDtos.MyQuestionResponse;
import com.dh.product.dto.ProductQuestionDtos.ProductQuestionResponse;
import com.dh.product.service.qna.ProductQuestionService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 고객용 상품 Q&amp;A 게시판 API (gateway#461).
 *
 * <p>고객 신원은 게이트웨이가 주입한 {@code X-User-Id}(Keycloak sub)만 신뢰한다.
 * 기존 AI RAG Q&amp;A({@code /api/products/qa})와는 별도 엔드포인트다.
 */
@RestController
public class ProductQuestionController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ProductQuestionService questionService;
    private final HiddenProductAccess hiddenProductAccess;

    public ProductQuestionController(
            ProductQuestionService questionService,
            HiddenProductAccess hiddenProductAccess) {
        this.questionService = questionService;
        this.hiddenProductAccess = hiddenProductAccess;
    }

    @GetMapping("/api/products/{productId}/questions")
    public ResponseEntity<List<ProductQuestionResponse>> listProductQuestions(
            @PathVariable Long productId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        hiddenProductAccess.requireVisible(productId, request);
        Page<ProductQuestionResponse> result = questionService.listPublic(
                productId, userId, pageRequest(page, size));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @PostMapping("/api/products/{productId}/questions")
    public ResponseEntity<ProductQuestionResponse> createQuestion(
            @PathVariable Long productId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Name", required = false) String userName,
            @RequestBody(required = false) CreateQuestionRequest request) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ProductQuestionResponse created = questionService.create(
                productId, userId, decodeUserName(userName), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/api/questions/me")
    public ResponseEntity<List<MyQuestionResponse>> listMyQuestions(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Page<MyQuestionResponse> result = questionService.listMine(userId, pageRequest(page, size));
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(result.getTotalElements()))
                .body(result.getContent());
    }

    @DeleteMapping("/api/questions/{publicId}")
    public ResponseEntity<Void> deleteMyQuestion(
            @PathVariable UUID publicId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        questionService.deleteMine(publicId, userId);
        return ResponseEntity.noContent().build();
    }

    private static String decodeUserName(String headerValue) {
        if (headerValue == null) {
            return null;
        }
        try {
            return URLDecoder.decode(headerValue, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return headerValue;
        }
    }

    private static PageRequest pageRequest(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        return PageRequest.of(safePage, safeSize);
    }
}
