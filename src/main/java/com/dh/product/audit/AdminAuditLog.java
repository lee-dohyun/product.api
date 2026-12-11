package com.dh.product.audit;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 관리자·파트너 행위 감사 기록 엔티티 (gateway#330).
 *
 * <p>보존 기간 표준: 2년(개인정보보호법 안전성 확보조치 기준).
 * {@code summary} 에는 개인정보·사업자 민감정보 원문(사업자등록번호·계좌·연락처·이메일 등)을 절대 저장하지 않는다.
 */
@Entity
@Table(name = "admin_audit_logs")
public class AdminAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_sub", nullable = false, length = 128)
    private String actorSub;

    @Column(name = "actor_roles", length = 255)
    private String actorRoles;

    @Column(name = "action", nullable = false, length = 64)
    private String action;

    @Column(name = "target_type", nullable = false, length = 64)
    private String targetType;

    @Column(name = "target_id", length = 128)
    private String targetId;

    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AdminAuditLog() {
    }

    public AdminAuditLog(
            String actorSub,
            String actorRoles,
            String action,
            String targetType,
            String targetId,
            String summary) {
        this.actorSub = actorSub;
        this.actorRoles = actorRoles;
        this.action = action;
        this.targetType = targetType;
        this.targetId = targetId;
        this.summary = summary;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getActorSub() {
        return actorSub;
    }

    public String getActorRoles() {
        return actorRoles;
    }

    public String getAction() {
        return action;
    }

    public String getTargetType() {
        return targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public String getSummary() {
        return summary;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
