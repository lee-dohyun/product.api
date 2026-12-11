package com.dh.product.audit;

import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.config.AdminPrincipal;
import com.dh.product.config.PartnerPrincipal;

/**
 * 관리자·파트너 쓰기 및 내부 민감정보 조회 감사 기록기 (gateway#330).
 *
 * <p>{@code REQUIRES_NEW} 쓰기 트랜잭션을 사용하므로 {@code @Transactional(readOnly = true)} 조회 경로에서도
 * 안전하게 독립 커밋된다.
 */
@Service
public class AdminAuditLogger {

    private final AdminAuditLogRepository repository;

    public AdminAuditLogger(AdminAuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AdminPrincipal admin, String action, String targetType, String targetId, String summary) {
        String actorSub = admin != null ? admin.actorId() : "unknown";
        String roles = admin != null ? formatRoles(admin.roles()) : null;
        record(actorSub, roles, action, targetType, targetId, summary);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPartner(
            PartnerPrincipal partner, String action, String targetType, String targetId, String summary) {
        String actorSub = partner != null && partner.subject() != null && !partner.subject().isBlank()
                ? "partner:" + partner.subject()
                : "partner:unknown";
        String roles = partner != null ? "PARTNER(sellerId=" + partner.sellerId() + ")" : "PARTNER";
        record(actorSub, roles, action, targetType, targetId, summary);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            String actorSub,
            String actorRoles,
            String action,
            String targetType,
            String targetId,
            String summary) {
        AdminAuditLog entry = new AdminAuditLog(
                truncate(actorSub == null || actorSub.isBlank() ? "unknown" : actorSub, 128),
                truncate(actorRoles, 255),
                truncate(action, 64),
                truncate(targetType, 64),
                truncate(targetId, 128),
                summary);
        repository.save(entry);
    }

    private static String formatRoles(Set<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return null;
        }
        return roles.stream().sorted().collect(Collectors.joining(","));
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
