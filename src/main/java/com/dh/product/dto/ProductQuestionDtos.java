package com.dh.product.dto;

import java.time.Instant;
import java.util.UUID;

import com.dh.product.domain.ProductQuestion;

/**
 * 상품 Q&amp;A API 요청·응답 DTO (gateway#461).
 *
 * <p>외부 응답의 {@code id} 필드는 순번 PK 가 아니라 {@code public_id}(UUID)다.
 */
public final class ProductQuestionDtos {

    public static final String SECRET_MASKED_TITLE = "비밀글입니다.";

    private ProductQuestionDtos() {
    }

    public record CreateQuestionRequest(
            String title,
            String content,
            Boolean secret) {
    }

    public record AnswerQuestionRequest(String answerContent) {
    }

    public record ProductQuestionResponse(
            UUID id,
            Long productId,
            String authorDisplayName,
            String title,
            String content,
            boolean secret,
            boolean masked,
            boolean mine,
            String status,
            String answerContent,
            String answeredByRole,
            Instant answeredAt,
            Instant createdAt,
            Instant updatedAt) {

        public static ProductQuestionResponse fromPublic(ProductQuestion q, String callerUserId) {
            boolean mine = callerUserId != null && !callerUserId.isBlank() && callerUserId.equals(q.getUserId());
            boolean masked = q.isSecret() && !mine;
            return new ProductQuestionResponse(
                    q.getPublicId(),
                    q.getProductId(),
                    maskDisplayName(q.getAuthorDisplayName()),
                    masked ? SECRET_MASKED_TITLE : q.getTitle(),
                    masked ? null : q.getContent(),
                    q.isSecret(),
                    masked,
                    mine,
                    q.getStatus().name(),
                    masked ? null : q.getAnswerContent(),
                    q.getAnsweredByRole() != null ? q.getAnsweredByRole().name() : null,
                    q.getAnsweredAt(),
                    q.getCreatedAt(),
                    q.getUpdatedAt());
        }
    }

    public record MyQuestionResponse(
            UUID id,
            Long productId,
            String productName,
            String authorDisplayName,
            String title,
            String content,
            boolean secret,
            String status,
            String answerContent,
            String answeredByRole,
            Instant answeredAt,
            Instant createdAt,
            Instant updatedAt) {

        public static MyQuestionResponse from(ProductQuestion q, String productName) {
            return new MyQuestionResponse(
                    q.getPublicId(),
                    q.getProductId(),
                    productName,
                    maskDisplayName(q.getAuthorDisplayName()),
                    q.getTitle(),
                    q.getContent(),
                    q.isSecret(),
                    q.getStatus().name(),
                    q.getAnswerContent(),
                    q.getAnsweredByRole() != null ? q.getAnsweredByRole().name() : null,
                    q.getAnsweredAt(),
                    q.getCreatedAt(),
                    q.getUpdatedAt());
        }
    }

    public record AdminQuestionResponse(
            UUID id,
            Long productId,
            String productName,
            String userId,
            String authorDisplayName,
            String title,
            String content,
            boolean secret,
            String status,
            String answerContent,
            String answeredBySub,
            String answeredByRole,
            Instant answeredAt,
            Instant createdAt,
            Instant updatedAt) {

        public static AdminQuestionResponse from(ProductQuestion q, String productName) {
            return new AdminQuestionResponse(
                    q.getPublicId(),
                    q.getProductId(),
                    productName,
                    q.getUserId(),
                    q.getAuthorDisplayName(),
                    q.getTitle(),
                    q.getContent(),
                    q.isSecret(),
                    q.getStatus().name(),
                    q.getAnswerContent(),
                    q.getAnsweredBySub(),
                    q.getAnsweredByRole() != null ? q.getAnsweredByRole().name() : null,
                    q.getAnsweredAt(),
                    q.getCreatedAt(),
                    q.getUpdatedAt());
        }
    }

    public record PartnerQuestionResponse(
            UUID id,
            Long productId,
            String productName,
            String authorDisplayName,
            String title,
            String content,
            boolean secret,
            String status,
            String answerContent,
            String answeredByRole,
            Instant answeredAt,
            Instant createdAt,
            Instant updatedAt) {

        public static PartnerQuestionResponse from(ProductQuestion q, String productName) {
            return new PartnerQuestionResponse(
                    q.getPublicId(),
                    q.getProductId(),
                    productName,
                    maskDisplayName(q.getAuthorDisplayName()),
                    q.getTitle(),
                    q.getContent(),
                    q.isSecret(),
                    q.getStatus().name(),
                    q.getAnswerContent(),
                    q.getAnsweredByRole() != null ? q.getAnsweredByRole().name() : null,
                    q.getAnsweredAt(),
                    q.getCreatedAt(),
                    q.getUpdatedAt());
        }
    }

    /** 작성자 표시명 마스킹. 공개/파트너 응답에서 원본 이름이 그대로 노출되지 않도록 한다. */
    public static String maskDisplayName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "고객";
        }
        String trimmed = raw.trim();
        int len = trimmed.codePointCount(0, trimmed.length());
        if (len <= 1) {
            return "*";
        }
        if (len == 2) {
            int firstEnd = trimmed.offsetByCodePoints(0, 1);
            return trimmed.substring(0, firstEnd) + "*";
        }
        if (len == 3) {
            int firstEnd = trimmed.offsetByCodePoints(0, 1);
            int lastStart = trimmed.offsetByCodePoints(0, len - 1);
            return trimmed.substring(0, firstEnd) + "*" + trimmed.substring(lastStart);
        }
        int prefixEnd = trimmed.offsetByCodePoints(0, 2);
        return trimmed.substring(0, prefixEnd) + "*".repeat(Math.min(len - 2, 4));
    }
}
