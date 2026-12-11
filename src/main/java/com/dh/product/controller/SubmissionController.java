package com.dh.product.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.audit.AdminAuditLogger;
import com.dh.product.config.AdminAuthInterceptor;
import com.dh.product.config.AdminPrincipal;
import com.dh.product.domain.ProductSubmission;
import com.dh.product.domain.SubmissionStatus;
import com.dh.product.dto.SubmissionDtos.ReviewRequest;
import com.dh.product.dto.SubmissionDtos.SubmissionResponse;
import com.dh.product.dto.SubmissionDtos.SubmissionSummaryResponse;
import com.dh.product.dto.SubmissionDtos.SubmitAcceptedResponse;
import com.dh.product.dto.SubmissionDtos.SubmitRequest;
import com.dh.product.service.submission.ProductSubmissionService;
import com.dh.product.service.submission.SubmissionValidationPublisher;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * 상품 검수 제출/심사 API(product.api#30).
 *
 * <p>제출은 <b>비동기 리소스</b>다 - {@code POST} 는 202 와 {@code submissionId} 만 돌려주고
 * 검증 결과(이슈 리포트)는 {@code GET /api/submissions/{id}} 로 조회한다. 동기 응답만으로는
 * "제출은 받았는데 다운스트림에서 걸렸다"를 표현할 수 없기 때문이다.
 *
 * <p>검증 실행 의뢰(publish)를 서비스가 아니라 여기서 하는 이유는
 * {@link ProductSubmissionService#submit} 주석에 있다 - 커밋 이후에 발행해야 한다.
 */
@RestController
@RequestMapping("/api/submissions")
public class SubmissionController {

    private final ProductSubmissionService submissionService;
    private final SubmissionValidationPublisher validationPublisher;
    private final AdminAuditLogger adminAuditLogger;

    public SubmissionController(
            ProductSubmissionService submissionService,
            SubmissionValidationPublisher validationPublisher,
            AdminAuditLogger adminAuditLogger) {
        this.submissionService = submissionService;
        this.validationPublisher = validationPublisher;
        this.adminAuditLogger = adminAuditLogger;
    }

    @PostMapping
    public ResponseEntity<SubmitAcceptedResponse> submit(
            @Valid @RequestBody SubmitRequest request, HttpServletRequest httpRequest) {
        AdminPrincipal admin = adminPrincipal(httpRequest);
        Long submissionId = submissionService.submit(request.productId(), adminActor(admin));
        validationPublisher.publish(submissionId);
        String status = submissionService.get(submissionId).getStatus().name();
        adminAuditLogger.record(admin, "SUBMISSION_SUBMIT", "SUBMISSION", String.valueOf(submissionId),
                "productId=" + request.productId() + ", status=" + status);
        return ResponseEntity.accepted().body(new SubmitAcceptedResponse(submissionId, status));
    }

    @GetMapping("/{id}")
    public SubmissionResponse get(@PathVariable Long id) {
        return submissionService.getResponse(id);
    }

    @GetMapping
    public List<SubmissionSummaryResponse> list(@RequestParam(required = false) String status) {
        SubmissionStatus filter = status != null ? SubmissionStatus.valueOf(status) : null;
        return submissionService.listSummaries(filter);
    }

    @PostMapping("/{id}/approve")
    public SubmissionResponse approve(
            @PathVariable Long id, @RequestBody(required = false) ReviewRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = adminPrincipal(httpRequest);
        submissionService.approve(id, adminActor(admin), request != null ? request.reviewNote() : null);
        // 쓰기 트랜잭션이 커밋된 뒤 별도 readOnly 트랜잭션으로 조회한다(#88).
        SubmissionResponse response = submissionService.getResponse(id);
        adminAuditLogger.record(admin, "SUBMISSION_APPROVE", "SUBMISSION", String.valueOf(id),
                "productId=" + response.productId() + ", status=" + response.status());
        return response;
    }

    @PostMapping("/{id}/request-fix")
    public SubmissionResponse requestFix(
            @PathVariable Long id, @RequestBody(required = false) ReviewRequest request,
            HttpServletRequest httpRequest) {
        AdminPrincipal admin = adminPrincipal(httpRequest);
        submissionService.requestFix(id, adminActor(admin), request != null ? request.reviewNote() : null);
        SubmissionResponse response = submissionService.getResponse(id);
        adminAuditLogger.record(admin, "SUBMISSION_REQUEST_FIX", "SUBMISSION", String.valueOf(id),
                "productId=" + response.productId() + ", status=" + response.status());
        return response;
    }

    @PostMapping("/{id}/resubmit")
    public ResponseEntity<SubmitAcceptedResponse> resubmit(@PathVariable Long id, HttpServletRequest httpRequest) {
        AdminPrincipal admin = adminPrincipal(httpRequest);
        submissionService.resubmit(id, adminActor(admin));
        validationPublisher.publish(id);
        String status = submissionService.get(id).getStatus().name();
        adminAuditLogger.record(admin, "SUBMISSION_RESUBMIT", "SUBMISSION", String.valueOf(id),
                "status=" + status);
        return ResponseEntity.accepted().body(new SubmitAcceptedResponse(id, status));
    }

    /** 인터셉터가 검증해 넣어둔 신원. 요청 본문으로 받으면 다른 관리자 이름으로 기록을 남길 수 있다. */
    private static AdminPrincipal adminPrincipal(HttpServletRequest request) {
        return (AdminPrincipal) request.getAttribute(AdminAuthInterceptor.PRINCIPAL_ATTRIBUTE);
    }

    private static String adminActor(AdminPrincipal admin) {
        return admin != null ? admin.actorId() : "unknown";
    }
}
