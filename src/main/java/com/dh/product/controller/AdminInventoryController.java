package com.dh.product.controller;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.domain.Inventory;
import com.dh.product.domain.InventoryTransaction;
import com.dh.product.domain.InventoryTransactionType;
import com.dh.product.domain.Product;
import com.dh.product.domain.ProductVariant;
import com.dh.product.repository.InventoryTransactionRepository;

import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.Predicate;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 관리자 재고 입출고 이력 조회 API (gateway#464).
 *
 * <p>{@link AdminAuthInterceptor} 가 {@code PRODUCT_MANAGER} / {@code SYSTEM_ADMIN} 역할을 검증한다.
 */
@RestController
@RequestMapping("/api/admin/inventory")
public class AdminInventoryController {

    private static final int MAX_PAGE_SIZE = 100;

    private final InventoryTransactionRepository transactionRepository;
    private final AdminAuditLogger auditLogger;

    public AdminInventoryController(
            InventoryTransactionRepository transactionRepository,
            AdminAuditLogger auditLogger) {
        this.transactionRepository = transactionRepository;
        this.auditLogger = auditLogger;
    }

    public record InventoryTransactionResponse(
            Long id,
            Long productId,
            String productName,
            Long variantId,
            String sku,
            String type,
            int quantityChange,
            int balanceAfter,
            Long orderId,
            String reason,
            LocalDateTime createdAt) {
    }

    @GetMapping("/transactions")
    @Transactional(readOnly = true)
    public ResponseEntity<List<InventoryTransactionResponse>> listTransactions(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(required = false) InventoryTransactionType type,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE_SIZE));

        Specification<InventoryTransaction> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Join<InventoryTransaction, Inventory> inventory = root.join("inventory");
            Join<Inventory, ProductVariant> variant = inventory.join("variant");
            Join<ProductVariant, Product> product = variant.join("product");

            if (productId != null) {
                predicates.add(cb.equal(product.get("id"), productId));
            }
            if (variantId != null) {
                predicates.add(cb.equal(variant.get("id"), variantId));
            }
            if (type != null) {
                predicates.add(cb.equal(root.get("type"), type));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from.atStartOfDay()));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), to.atTime(LocalTime.MAX)));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<InventoryTransaction> found = transactionRepository.findAll(
                spec,
                PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt", "id")));

        List<InventoryTransactionResponse> items = found.getContent().stream()
                .map(tx -> {
                    ProductVariant variant = tx.getInventory().getVariant();
                    Product product = variant.getProduct();
                    return new InventoryTransactionResponse(
                            tx.getId(),
                            product.getId(),
                            product.getName(),
                            variant.getId(),
                            variant.getSku(),
                            tx.getType().name(),
                            tx.getQuantityChange(),
                            tx.getBalanceAfter(),
                            tx.getOrderId(),
                            tx.getReason(),
                            tx.getCreatedAt());
                })
                .toList();

        AdminPrincipal admin = (AdminPrincipal) request.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
        auditLogger.record(admin, "INVENTORY_TRANSACTION_LIST_VIEW", "INVENTORY",
                productId != null ? "product:" + productId : "ALL",
                "page=" + safePage + ", size=" + safeSize + ", total=" + found.getTotalElements());

        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(found.getTotalElements()))
                .body(items);
    }
}
