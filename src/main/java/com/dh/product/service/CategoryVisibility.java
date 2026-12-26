package com.dh.product.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.dh.product.domain.Category;

/**
 * 고객에게 보여 줄 카테고리 판정(gateway#447).
 *
 * <p>자신과 상위가 모두 활성이면 보인다. 숨긴 카테고리라도 자신이나 하위에 판매 중(LIVE) 상품이 있으면 보인다 -
 * 데모를 내린 뒤 같은 카테고리에 실제 상품을 올렸을 때 메뉴에서 찾을 수 없는 상태를 막는다.
 */
final class CategoryVisibility {

    private CategoryVisibility() {
    }

    /** 입력 순서를 유지해 보이는 카테고리만 돌려준다. */
    static List<Category> visible(List<Category> all, Collection<Long> categoryIdsWithLiveProduct) {
        Map<Long, Category> byId = new HashMap<>();
        all.forEach(c -> byId.put(c.getId(), c));

        Set<Long> forced = new HashSet<>();
        for (Long id : categoryIdsWithLiveProduct) {
            for (Category c = byId.get(id); c != null && forced.add(c.getId()); c = parentOf(c, byId)) {
                // 상위까지 함께 보이게 한다.
            }
        }
        return all.stream().filter(c -> forced.contains(c.getId()) || activeUpToRoot(c, byId)).toList();
    }

    private static boolean activeUpToRoot(Category category, Map<Long, Category> byId) {
        for (Category c = category; c != null; c = parentOf(c, byId)) {
            if (!c.isActive()) {
                return false;
            }
        }
        return true;
    }

    private static Category parentOf(Category category, Map<Long, Category> byId) {
        return category.getParent() == null ? null : byId.get(category.getParent().getId());
    }
}
