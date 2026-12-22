package com.dh.product.service.banner;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Set;

import com.dh.product.dto.BannerDtos.BannerRequest;

/**
 * 배너 입력값 규칙 (gateway#415).
 *
 * <p>store.front 는 이 값들을 검증 없이 메인 화면에 그대로 쓴다. 여기서 놓친 값은 배너 하나가 아니라
 * 메인 페이지를 망가뜨린다 - 미정의 색 토큰은 배경을 투명하게 만들고(V7), {@code next/image} 는 등록되지 않은
 * 호스트의 이미지에서, {@code next/link} 는 null 링크에서 렌더링 예외를 던진다.
 */
public final class BannerRules {

    /**
     * 배경으로 쓸 수 있는 색. {@code @posselect/ui} tokens.css 에 실제로 있고, 배너의 흰 글씨가 읽히는
     * 진한 색만 둔다. admin.front {@code lib/banners.ts} 의 선택지와 값이 같아야 한다 - 토큰이 실존하는지는
     * 그쪽 테스트가 설치된 tokens.css 와 대조한다.
     */
    public static final Set<String> BG_COLORS = Set.of(
            "var(--color-accent)",
            "var(--color-accent-600)",
            "var(--color-accent-700)",
            "var(--color-accent-800)",
            "var(--color-accent-2-600)",
            "var(--color-accent-2-700)",
            "var(--color-highlight-600)",
            "var(--color-highlight-700)",
            "var(--color-neutral-800)");

    /** store.front next.config.ts 의 images.remotePatterns 와 같은 호스트. */
    private static final List<String> IMAGE_HOSTS = List.of("image.posselect.com", "posselect.com");

    private static final int MAX_TEXT = 255;
    private static final int MAX_URL = 500;
    private static final int MAX_SORT_ORDER = 9999;

    private BannerRules() {
    }

    /** 앞뒤 공백을 없애고 빈 선택값을 null 로 바꾼 요청을 돌려준다. 규칙을 어기면 {@link InvalidBannerException}. */
    public static BannerRequest normalize(BannerRequest request) {
        if (request == null) {
            throw new InvalidBannerException("요청 본문이 비어 있습니다.");
        }
        String title = trimToNull(request.title());
        if (title == null || title.length() > MAX_TEXT) {
            throw new InvalidBannerException("제목은 1~255자로 입력해 주세요.");
        }
        String subtitle = trimToNull(request.subtitle());
        if (subtitle != null && subtitle.length() > MAX_TEXT) {
            throw new InvalidBannerException("부제목은 255자 이하로 입력해 주세요.");
        }
        String imageUrl = trimToNull(request.imageUrl());
        if (imageUrl != null && !isAllowedImage(imageUrl)) {
            throw new InvalidBannerException("이미지는 image.posselect.com 에 올린 주소만 쓸 수 있습니다.");
        }
        String link = trimToNull(request.link());
        if (link == null || !isAllowedLink(link)) {
            throw new InvalidBannerException("연결 주소는 / 로 시작하는 경로나 https://…posselect.com 주소로 입력해 주세요.");
        }
        if (request.bgColor() == null || !BG_COLORS.contains(request.bgColor())) {
            throw new InvalidBannerException("배경색은 목록에 있는 색만 고를 수 있습니다.");
        }
        Integer sortOrder = request.sortOrder();
        if (sortOrder == null || sortOrder < 0 || sortOrder > MAX_SORT_ORDER) {
            throw new InvalidBannerException("정렬 순서는 0~9999 사이 정수로 입력해 주세요.");
        }
        if (request.active() == null) {
            throw new InvalidBannerException("사용 여부를 지정해 주세요.");
        }
        if (request.startsAt() != null && request.endsAt() != null && !request.endsAt().isAfter(request.startsAt())) {
            throw new InvalidBannerException("노출 종료는 노출 시작보다 뒤여야 합니다.");
        }
        return new BannerRequest(title, subtitle, imageUrl, link, request.bgColor(), sortOrder,
                request.active(), request.startsAt(), request.endsAt());
    }

    private static boolean isAllowedImage(String value) {
        URI uri = parse(value);
        return uri != null && isPlainHttps(uri) && IMAGE_HOSTS.contains(uri.getHost());
    }

    private static boolean isAllowedLink(String value) {
        URI uri = parse(value);
        if (uri == null) {
            return false;
        }
        // "//evil.com" 은 / 로 시작하지만 다른 사이트로 나간다 - URI 로는 authority 가 있는 주소다.
        if (value.startsWith("/")) {
            return uri.getRawAuthority() == null && !value.startsWith("//");
        }
        String host = uri.getHost();
        return isPlainHttps(uri) && (host.equals("posselect.com") || host.endsWith(".posselect.com"));
    }

    private static boolean isPlainHttps(URI uri) {
        return "https".equals(uri.getScheme()) && uri.getHost() != null
                && uri.getRawUserInfo() == null && uri.getPort() == -1;
    }

    private static URI parse(String value) {
        if (value.length() > MAX_URL) {
            return null;
        }
        try {
            // 역슬래시·공백·제어문자는 여기서 걸린다(브라우저가 "/\evil.com" 을 "//evil.com" 으로 읽는 우회 차단).
            return new URI(value);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
