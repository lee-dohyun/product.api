package com.dh.product.controller;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.audit.AdminAuditLogQueryService;
import com.dh.product.audit.AdminAuditLogQueryService.Filter;
import com.dh.product.audit.AdminAuditLogQueryService.Result;

/**
 * 감사 기록 조회(gateway#416). SYSTEM_ADMIN 만 볼 수 있다(검사는 {@code AdminAuthInterceptor}).
 */
@RestController
@RequestMapping("/api/admin/audit-logs")
public class AdminAuditLogController {

    private final AdminAuditLogQueryService service;

    public AdminAuditLogController(AdminAuditLogQueryService service) {
        this.service = service;
    }

    @GetMapping
    public Result search(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.search(new Filter(from, to, actor, action, targetType, targetId), page, size);
    }
}
