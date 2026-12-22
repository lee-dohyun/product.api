package com.dh.product.dto;

import java.time.Instant;

/**
 * 메인 페이지 배너 노출을 위한 데이터 전송 객체 모음
 */
public class BannerDtos {

    /**
     * 클라이언트(프론트엔드)에 전달할 배너 정보
     */
    public record BannerResponse(
            Long id,
            String title,
            String subtitle,
            String imageUrl,
            String link,
            String bgColor
    ) {}

    /** 배너 생성·수정 요청(gateway#415). 수정은 전체 교체라 두 요청의 모양이 같다. */
    public record BannerRequest(
            String title,
            String subtitle,
            String imageUrl,
            String link,
            String bgColor,
            Integer sortOrder,
            Boolean active,
            Instant startsAt,
            Instant endsAt
    ) {}

    /** 관리 화면용 배너. 공개 응답({@link BannerResponse})과 달리 비활성·기간 밖 배너도 담는다. */
    public record AdminBannerResponse(
            Long id,
            String title,
            String subtitle,
            String imageUrl,
            String link,
            String bgColor,
            int sortOrder,
            boolean active,
            Instant startsAt,
            Instant endsAt
    ) {}
}
