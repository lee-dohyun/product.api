package com.dh.product.repository;

import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import com.dh.product.domain.Product;
import com.dh.product.domain.ProductStatus;

public interface ProductRepository extends JpaRepository<Product, Long>, JpaSpecificationExecutor<Product> {

    /**
     * 판매자가 판매 가능(ACTIVE)이 아닌 상품 id(product.api#100). 정지·해지 판매자의 상품은 노출은 두고
     * 구매만 막는다 — 판정은 PurchaseRules 가 이 결과로 한다. 엔티티 대신 id 만 받는 것은 장바구니
     * 경로가 트랜잭션 밖이라(open-in-view=false) LAZY seller 를 건드릴 수 없기 때문이다.
     */
    @Query("SELECT p.id FROM Product p WHERE p.id IN :ids AND p.seller.status <> com.dh.product.domain.SellerStatus.ACTIVE")
    List<Long> findIdsWithInactiveSeller(@Param("ids") Collection<Long> ids);

    List<Product> findByCategoryId(Long categoryId);

    /**
     * 이 카테고리에 달린 상품 수. 카테고리 삭제 차단 판정에 쓴다 - products.category_id 는
     * NOT NULL FK 라, 상품이 달린 카테고리를 그냥 지우면 DB 제약 위반으로 500 이 난다.
     * 사전에 세어 보고 409 로 명확히 거부하기 위한 것이다.
     */
    long countByCategoryId(Long categoryId);

    List<Product> findByCategoryIdAndNameContainingIgnoreCase(Long categoryId, String name);

    List<Product> findByOrderByCreatedAtDesc(Pageable pageable);

    List<Product> findByOrderByIdDesc(Pageable pageable);

    // 메인 페이지용 LIVE 한정 조회(product.api#74). 조회 후 걸러내면 limit 개수보다 적게 나오므로
    // 상태 조건을 쿼리에 넣는다.
    List<Product> findByStatusOrderByCreatedAtDesc(ProductStatus status, Pageable pageable);

    List<Product> findByStatusOrderByIdDesc(ProductStatus status, Pageable pageable);

    List<Product> findByIdInAndStatus(Collection<Long> ids, ProductStatus status);

    /**
     * 같은 카테고리의 다른 LIVE 상품을 리뷰 수·평점·최신 순으로 결정적으로 반환한다(product.api#177).
     *
     * @author lee-dohyun
     * @since 2026-12-25
     * @see <a href="https://github.com/lee-dohyun/product.api/issues/177">product.api#177</a>
     */
    @Query("""
            SELECT p FROM Product p
            WHERE p.category.id = :categoryId
              AND p.status = com.dh.product.domain.ProductStatus.LIVE
              AND p.id <> :excludeId
            ORDER BY p.reviewCount DESC, p.ratingAvg DESC NULLS LAST, p.id DESC
            """)
    List<Product> findRelatedLive(
            @Param("categoryId") Long categoryId,
            @Param("excludeId") Long excludeId,
            Pageable pageable);

    /**
     * 대분류마다 하위 카테고리 전체에서 최신 LIVE 상품 {@code perRoot} 건의 id(product.api#160).
     * 카테고리별로 최신 {@code perRoot} 건씩만 인덱스(V30)로 읽은 뒤 대분류 안에서 다시 추린다 -
     * 상품 수가 늘어도 읽는 행은 카테고리 수에만 비례한다. 등록 시각이 같으면 id 가 큰 쪽이 먼저다.
     */
    @Query(nativeQuery = true, value = """
            WITH RECURSIVE tree(category_id, root_id) AS (
                SELECT c.id, c.id FROM categories c WHERE c.parent_id IS NULL
                UNION ALL
                SELECT c.id, t.root_id FROM categories c JOIN tree t ON c.parent_id = t.category_id
            )
            SELECT ranked.root_id AS "rootId", ranked.id AS "productId"
            FROM (
                SELECT t.root_id, p.id,
                       ROW_NUMBER() OVER (PARTITION BY t.root_id ORDER BY p.created_at DESC, p.id DESC) AS rn
                FROM tree t
                CROSS JOIN LATERAL (
                    SELECT x.id, x.created_at FROM products x
                    WHERE x.category_id = t.category_id AND x.status = 'LIVE'
                    ORDER BY x.created_at DESC, x.id DESC
                    LIMIT :perRoot
                ) p
            ) ranked
            WHERE ranked.rn <= :perRoot
            ORDER BY ranked.root_id, ranked.rn
            """)
    List<RootProductId> findNewestLiveIdsPerRoot(@Param("perRoot") int perRoot);

    interface RootProductId {
        Long getRootId();

        Long getProductId();
    }

    /** 파트너 포털의 "내 상품" 목록(product.api#75). 상태와 무관하게 그 판매자의 전부. */
    List<Product> findBySellerIdOrderByIdDesc(Long sellerId);

    /**
     * 파트너의 수정·제출 판정과 쓰기 사이에 다른 요청이 끼어들지 못하게 상품 행을 잠근다(product.api#75).
     * 잠그지 않으면 "검수 중이 아님"을 확인한 직후 제출이 커밋돼, 심사자가 본 것과 다른 내용이 승인될 수 있다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(@Param("id") Long id);

    /** 판매 중 상품이 하나라도 직접 달린 카테고리 id(gateway#447). */
    @Query("SELECT DISTINCT p.category.id FROM Product p WHERE p.status = com.dh.product.domain.ProductStatus.LIVE")
    List<Long> findCategoryIdsWithLiveProduct();
}
