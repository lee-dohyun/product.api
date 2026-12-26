package com.dh.product.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public class SellerDtos {

    public record SellerResponse(
            Long id,
            String name,
            String businessRegistrationNo,
            String mailOrderSalesNo,
            String representativeName,
            String address,
            String phone,
            String email,
            String status,
            String type,
            String settlementBank,
            String settlementAccount,
            String shippingOriginAddress,
            String returnAddress,
            String shippingFeePolicy,
            String csContact,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record SellerSummaryResponse(
            Long id,
            String name,
            String status,
            String type,
            LocalDateTime createdAt) {
    }

    /** 공급사 신규 등록. type은 항상 SUPPLIER로 고정한다 - FIRST_PARTY는 시딩 1건뿐, SELLER(3P)는 아직 미사용. */
    public record SellerCreateRequest(
            @NotBlank String name,
            @NotBlank String businessRegistrationNo,
            String mailOrderSalesNo,
            @NotBlank String representativeName,
            @NotBlank String address,
            @NotBlank String phone,
            @NotBlank String email) {
    }

    /** 협력사가 가입 화면에 적은 사업자 정보(gateway#433). auth.api 만 보낸다. */
    public record SellerApplicationRequest(
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 20) String businessRegistrationNo,
            @Size(max = 30) String mailOrderSalesNo,
            @NotBlank @Size(max = 100) String representativeName,
            @NotBlank @Size(max = 300) String address,
            @NotBlank @Size(max = 30) String phone,
            @NotBlank @Size(max = 200) String email) {
    }

    /** 화면 가입으로 만들어진 판매자의 심사 상태(gateway#433). */
    public record SignupSellerResponse(Long sellerId, UUID signupApplicationId, String name, String status) {
    }

    /** 기본 정보 + 판매 설정을 함께 수정한다 - 심사 상태 전이는 별도 엔드포인트(SellerTransitionRequest). */
    public record SellerUpdateRequest(
            @NotBlank String name,
            @NotBlank String businessRegistrationNo,
            String mailOrderSalesNo,
            @NotBlank String representativeName,
            @NotBlank String address,
            @NotBlank String phone,
            @NotBlank String email,
            String settlementBank,
            String settlementAccount,
            String shippingOriginAddress,
            String returnAddress,
            String shippingFeePolicy,
            String csContact) {
    }

    /**
     * 상태 전이 요청. toStatus만 받고 changedBy는 컨트롤러가 인증된 관리자 이메일로 채운다 -
     * 요청 본문으로 받으면 위조 가능하다.
     */
    public record SellerTransitionRequest(
            @NotNull String toStatus,
            String reasonCode,
            String reasonNote) {
    }

    public record SellerStatusHistoryResponse(
            Long id,
            String fromStatus,
            String toStatus,
            String reasonCode,
            String reasonNote,
            String changedBy,
            LocalDateTime createdAt) {
    }

    public record SellerDocumentCreateRequest(
            @NotBlank String docType,
            @NotBlank String fileKey,
            LocalDate issuedAt) {
    }

    public record SellerDocumentResponse(
            Long id,
            String docType,
            String fileKey,
            LocalDate issuedAt,
            LocalDateTime verifiedAt,
            String rejectReason,
            LocalDateTime createdAt) {
    }

    public record SellerDetailResponse(
            SellerResponse seller,
            List<SellerDocumentResponse> documents,
            List<SellerStatusHistoryResponse> history) {
    }

    /**
     * 상품 상세에 공개하는 판매자 정보(product.front#36). 전자상거래법상 청약 전 제공 의무 항목
     * (상호·대표자·주소·전화·이메일·사업자등록번호·통신판매업 신고번호)만 담는다 — 정산 계좌·출고지 등
     * 내부 정보는 절대 넣지 않는다. 판매자 상세({@code GET /api/sellers/{id}})는 직원 전용이다(product.api#74).
     */
    public record PublicSellerInfo(
            String name,
            String representativeName,
            String businessRegistrationNo,
            String mailOrderSalesNo,
            String address,
            String phone,
            String email,
            String csContact) {
    }
}
