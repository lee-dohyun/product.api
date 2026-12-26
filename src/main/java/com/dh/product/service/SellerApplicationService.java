package com.dh.product.service;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dh.product.domain.Seller;
import com.dh.product.domain.SellerStatus;
import com.dh.product.domain.SellerStatusHistory;
import com.dh.product.domain.SellerType;
import com.dh.product.dto.SellerDtos.SellerApplicationRequest;
import com.dh.product.dto.SellerDtos.SignupSellerResponse;
import com.dh.product.repository.SellerRepository;
import com.dh.product.repository.SellerStatusHistoryRepository;

/**
 * 협력사가 화면에서 직접 낸 가입 신청을 입점 심사에 올린다 (gateway#433). 심사와 승인은 {@link SellerService} 가 맡는다.
 */
@Service
public class SellerApplicationService {

    static final String CHANGED_BY = "partner-signup";

    private final SellerRepository sellerRepository;
    private final SellerStatusHistoryRepository historyRepository;

    public SellerApplicationService(
            SellerRepository sellerRepository, SellerStatusHistoryRepository historyRepository) {
        this.sellerRepository = sellerRepository;
        this.historyRepository = historyRepository;
    }

    /**
     * 신청을 심사 대기({@code SUBMITTED})로 올린다. 같은 신청 번호로 다시 오면 심사 시작 전이면 내용을 고치고,
     * 반려됐으면 고쳐서 다시 심사 대기로 돌린다. 담당자가 보고 있거나 이미 승인한 판매자는 바꾸지 않는다.
     */
    @Transactional
    public void submit(UUID applicationId, SellerApplicationRequest request) {
        Seller seller = sellerRepository.findBySignupApplicationIdForUpdate(applicationId).orElse(null);
        SellerStatus from = null;
        if (seller == null) {
            seller = new Seller();
            seller.setSignupApplicationId(applicationId);
            seller.setType(SellerType.SUPPLIER);
        } else {
            from = seller.getStatus();
            if (from != SellerStatus.SUBMITTED && from != SellerStatus.REJECTED) {
                return;
            }
        }
        seller.setName(request.name());
        seller.setBusinessRegistrationNo(request.businessRegistrationNo());
        seller.setMailOrderSalesNo(request.mailOrderSalesNo());
        seller.setRepresentativeName(request.representativeName());
        seller.setAddress(request.address());
        seller.setPhone(request.phone());
        seller.setEmail(request.email());
        seller.setStatus(SellerStatus.SUBMITTED);
        Seller saved = sellerRepository.save(seller);
        if (from != SellerStatus.SUBMITTED) {
            historyRepository.save(new SellerStatusHistory(
                    saved, from, SellerStatus.SUBMITTED, null, null, CHANGED_BY));
        }
    }

    /** 화면 가입으로 만들어진 판매자가 아니면 empty. */
    @Transactional(readOnly = true)
    public Optional<SignupSellerResponse> findBySeller(Long sellerId) {
        return sellerRepository.findById(sellerId)
                .filter(s -> s.getSignupApplicationId() != null)
                .map(s -> new SignupSellerResponse(
                        s.getId(), s.getSignupApplicationId(), s.getName(), s.getStatus().name()));
    }
}
