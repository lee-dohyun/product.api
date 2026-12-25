package com.dh.product.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.dh.product.domain.RestockAlert;

import jakarta.validation.constraints.NotNull;

/** 재입고 알림 API 요청·응답 DTO (gateway#462). */
public final class RestockAlertDtos {

    private RestockAlertDtos() {
    }

    public record CreateRestockAlertRequest(@NotNull Long variantId) {
    }

    public record RestockAlertResponse(
            UUID id,
            Long productId,
            Long variantId,
            String status,
            Instant createdAt) {

        public static RestockAlertResponse from(RestockAlert alert) {
            return new RestockAlertResponse(
                    alert.getPublicId(),
                    alert.getProductId(),
                    alert.getVariantId(),
                    alert.getStatus().name(),
                    alert.getCreatedAt());
        }
    }

    public record RestockAlertSubscriptionResponse(
            UUID id,
            Long productId,
            String productName,
            Long variantId,
            String sku,
            String status,
            Instant createdAt) {
    }

    public record ProductRestockSubscriptionsResponse(List<Long> subscribedVariantIds) {
    }
}
