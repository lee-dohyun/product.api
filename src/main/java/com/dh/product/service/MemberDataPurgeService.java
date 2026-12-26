package com.dh.product.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.dh.product.repository.ProductReviewRepository;
import com.dh.product.repository.WishlistRepository;

/**
 * 탈퇴한 회원이 이 서비스에 남긴 개인정보를 파기한다 (gateway#446).
 *
 * <ul>
 *   <li>상품 리뷰: 작성자 이름과 회원 연결을 지우고 별점·내용은 남긴다(평점 집계는 그대로다)</li>
 *   <li>찜, 회원 장바구니: 삭제</li>
 * </ul>
 *
 * <p>여러 번 불러도 결과가 같다. DB 는 한 트랜잭션으로 처리하고 Redis 는 그 뒤에 지운다. Redis 가 실패하면
 * 예외를 그대로 올려 호출부(auth.api)가 전체를 다시 시도하게 한다.
 */
@Service
public class MemberDataPurgeService {

    private final ProductReviewRepository reviewRepository;
    private final WishlistRepository wishlistRepository;
    private final CartService cartService;
    private final TransactionTemplate transactionTemplate;

    public MemberDataPurgeService(
            ProductReviewRepository reviewRepository,
            WishlistRepository wishlistRepository,
            CartService cartService,
            TransactionTemplate transactionTemplate) {
        this.reviewRepository = reviewRepository;
        this.wishlistRepository = wishlistRepository;
        this.cartService = cartService;
        this.transactionTemplate = transactionTemplate;
    }

    public record PurgeResult(int anonymizedReviews, int deletedWishlistItems) {
    }

    public PurgeResult purge(String userId) {
        PurgeResult result = transactionTemplate.execute(status -> new PurgeResult(
                reviewRepository.anonymizeByUserId(userId),
                wishlistRepository.deleteAllByUserId(userId)));
        cartService.clear(CartService.userCartId(userId));
        return result;
    }
}
