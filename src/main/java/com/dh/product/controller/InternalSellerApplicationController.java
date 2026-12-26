package com.dh.product.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dh.product.dto.SellerDtos.SellerApplicationRequest;
import com.dh.product.dto.SellerDtos.SignupSellerResponse;
import com.dh.product.service.SellerApplicationService;

import jakarta.validation.Valid;

/**
 * 협력사 화면 가입 때 auth.api 가 클러스터 내부망으로만 호출한다 (gateway#433). {@code /internal/**} 은 게이트웨이에
 * 라우트가 없어 외부에서 도달할 수 없다. 이메일 확인은 auth.api 가 끝낸 뒤다.
 */
@RestController
@RequestMapping("/internal/seller-applications")
public class InternalSellerApplicationController {

    private final SellerApplicationService service;

    public InternalSellerApplicationController(SellerApplicationService service) {
        this.service = service;
    }

    /** 처리 결과(새로 만듦·고침·그대로 둠)를 구분하지 않고 204 다. */
    @PutMapping("/{applicationId}")
    public ResponseEntity<Void> submit(
            @PathVariable UUID applicationId, @Valid @RequestBody SellerApplicationRequest request) {
        service.submit(applicationId, request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/by-seller/{sellerId}")
    public ResponseEntity<SignupSellerResponse> findBySeller(@PathVariable Long sellerId) {
        return ResponseEntity.of(service.findBySeller(sellerId));
    }
}
