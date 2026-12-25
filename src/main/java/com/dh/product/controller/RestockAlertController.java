package com.dh.product.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.dto.RestockAlertDtos.CreateRestockAlertRequest;
import com.dh.product.dto.RestockAlertDtos.ProductRestockSubscriptionsResponse;
import com.dh.product.dto.RestockAlertDtos.RestockAlertResponse;
import com.dh.product.dto.RestockAlertDtos.RestockAlertSubscriptionResponse;
import com.dh.product.service.restock.RestockAlertService;
import com.dh.product.service.restock.RestockAlertStore.SubscribeOutcome;

import jakarta.validation.Valid;

/**
 * 고객 재입고 알림 신청 API (gateway#462).
 *
 * <p>고객 신원은 게이트웨이가 주입한 {@code X-User-Id}(Keycloak sub)만 신뢰한다.
 */
@RestController
@RequestMapping("/api/restock-alerts")
public class RestockAlertController {

    private final RestockAlertService restockAlertService;

    public RestockAlertController(RestockAlertService restockAlertService) {
        this.restockAlertService = restockAlertService;
    }

    @PostMapping
    public ResponseEntity<RestockAlertResponse> subscribe(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @Valid @RequestBody CreateRestockAlertRequest request) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        SubscribeOutcome outcome = restockAlertService.subscribe(userId, request.variantId());
        HttpStatus status = outcome.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(outcome.response());
    }

    @DeleteMapping("/variants/{variantId}")
    public ResponseEntity<Void> cancel(
            @PathVariable Long variantId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        restockAlertService.cancel(userId, variantId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/products/{productId}")
    public ResponseEntity<ProductRestockSubscriptionsResponse> getProductSubscriptions(
            @PathVariable Long productId,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        return ResponseEntity.ok(restockAlertService.getProductSubscriptions(productId, userId));
    }

    @GetMapping("/me")
    public ResponseEntity<List<RestockAlertSubscriptionResponse>> listMine(
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        if (userId == null || userId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(restockAlertService.listMine(userId));
    }
}
