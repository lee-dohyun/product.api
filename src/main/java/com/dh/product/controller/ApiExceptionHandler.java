package com.dh.product.controller;

import java.util.NoSuchElementException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;

import com.dh.product.service.GuestWishlistLimitException;
import com.dh.product.service.InvalidProductPolicyException;
import com.dh.product.service.PurchaseRuleViolationException;
import com.dh.product.service.partner.InvalidPartnerRequestException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.dh.product.service.CategoryHierarchyException;
import com.dh.product.service.offer.InvalidOfferResolveRequestException;
import com.dh.product.service.rag.RagUnavailableException;
import com.dh.product.service.banner.InvalidBannerException;
import com.dh.product.service.qna.InvalidQuestionRequestException;
import com.dh.product.service.review.InvalidReviewRequestException;
import com.dh.product.service.review.ReviewIneligibleException;
import com.dh.product.service.review.ReviewOrderApiUnavailableException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    // Messages 헬퍼 대신 MessageSource 를 직접 받는다 — @WebMvcTest 슬라이스는 @Component 인 Messages 를
    // 싣지 않아 컨텍스트가 안 뜨지만, MessageSource 는 자동설정이라 슬라이스에도 항상 있다.
    private final MessageSource messageSource;

    public ApiExceptionHandler(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /**
     * 고객에게 보이는 구매 불가 사유 — 요청 로케일로 해석해서 내려준다(gateway#68).
     * IllegalStateException 핸들러보다 구체적이므로 Spring 이 이쪽을 먼저 고른다.
     */
    @ExceptionHandler(PurchaseRuleViolationException.class)
    public ResponseEntity<String> handlePurchaseRule(PurchaseRuleViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(messageSource.getMessage(e.getMessageKey(), e.getMessageArgs(), LocaleContextHolder.getLocale()));
    }

    /** 비회원 찜 상한(gateway#479). 409 는 화면이 "이미 찜함"으로 읽으므로 쓰지 않는다. */
    @ExceptionHandler(GuestWishlistLimitException.class)
    public ResponseEntity<String> handleGuestWishlistLimit(GuestWishlistLimitException e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                .body(messageSource.getMessage("wishlist.guestLimit", new Object[] {e.getLimit()},
                        LocaleContextHolder.getLocale()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<String> handleNotFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
    }

    /**
     * 상품당 진행 중 검수 1건 제약(V19) 위반만 409 로 바꾼다 - 동시에 두 번 제출한 쪽이 받는다.
     * 다른 무결성 위반까지 409 로 뭉개면 진짜 버그가 "충돌"로 숨으므로 그 외에는 그대로 500 이다.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<String> handleIntegrity(DataIntegrityViolationException e) {
        String message = String.valueOf(e.getMostSpecificCause().getMessage());
        if (message.contains("uq_product_submissions_open_per_product")) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("이미 검수가 진행 중인 상품입니다.");
        }
        if (message.contains("uq_product_reviews_order_item")) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("이미 리뷰를 작성한 주문 항목입니다.");
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("internal error");
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<String> handleConflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
    }

    /**
     * 주문 차감은 낙관적 락을 쓰지 않지만(product.api#35) 재고 복원과 관리자 수동 조정은 여전히
     * {@code @Version} 에 기댄다. 그 경로가 차감과 겹쳐 지면 다시 보내면 되는 요청이므로 500 이 아니라 409 다.
     */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<String> handleOptimisticLock(OptimisticLockingFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body("요청이 동시에 처리되어 재시도가 필요합니다.");
    }

    /**
     * 카테고리 계층 규칙 위반(자기 자신/자손을 부모로, 2뎁스 초과)은 클라이언트가 고칠 수 있는
     * 잘못된 요청이므로 400 이다. 이 예외 하나만 매핑하는 이유는 예외 클래스 주석 참고 -
     * 범용 IllegalArgumentException 에 걸면 무관한 엔드포인트의 응답 코드가 같이 바뀐다.
     */
    @ExceptionHandler(InvalidProductPolicyException.class)
    public ResponseEntity<String> handleInvalidPolicy(InvalidProductPolicyException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler(InvalidPartnerRequestException.class)
    public ResponseEntity<String> handleInvalidPartnerRequest(InvalidPartnerRequestException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler(CategoryHierarchyException.class)
    public ResponseEntity<String> handleBadRequest(CategoryHierarchyException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    /** {@code /internal/offers/resolve} 의 ids/variantIds 규칙 위반 - 호출자가 고칠 요청 오류라 400. */
    @ExceptionHandler(InvalidOfferResolveRequestException.class)
    public ResponseEntity<String> handleInvalidOfferResolveRequest(InvalidOfferResolveRequestException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    /**
     * 상품 Q&A 를 쓸 수 없을 때. 예외 메시지는 운영자용 원인(키 미등록 등)이라 로그에만 남기고,
     * 본문에는 요청 로케일의 안내 문구를 싣는다(gateway#68) — 내부 설정 이름을 응답에 드러내지 않는다.
     */
    @ExceptionHandler(RagUnavailableException.class)
    public ResponseEntity<String> handleRagUnavailable(RagUnavailableException e) {
        log.warn("상품 Q&A 사용 불가: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(messageSource.getMessage("qa.unavailable", null, LocaleContextHolder.getLocale()));
    }

    @ExceptionHandler(InvalidReviewRequestException.class)
    public ResponseEntity<String> handleInvalidReviewRequest(InvalidReviewRequestException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler(InvalidQuestionRequestException.class)
    public ResponseEntity<String> handleInvalidQuestionRequest(InvalidQuestionRequestException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler(InvalidBannerException.class)
    public ResponseEntity<String> handleInvalidBanner(InvalidBannerException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler(ReviewIneligibleException.class)
    public ResponseEntity<String> handleReviewIneligible(ReviewIneligibleException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
    }

    @ExceptionHandler(ReviewOrderApiUnavailableException.class)
    public ResponseEntity<String> handleReviewOrderApiUnavailable(ReviewOrderApiUnavailableException e) {
        log.warn("리뷰 자격 확인용 주문 서비스 호출 불가: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("주문 정보를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }
}
