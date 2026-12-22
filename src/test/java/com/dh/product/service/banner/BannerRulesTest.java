package com.dh.product.service.banner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.dh.product.dto.BannerDtos.BannerRequest;

class BannerRulesTest {

    private static final Instant T = Instant.parse("2027-01-01T00:00:00Z");

    private static BannerRequest with(String image, String link, String color, Instant from, Instant to) {
        return new BannerRequest(" 제목 ", " ", image, link, color, 10, true, from, to);
    }

    private static void rejects(BannerRequest request, String message) {
        assertThatThrownBy(() -> BannerRules.normalize(request))
                .isInstanceOf(InvalidBannerException.class).hasMessageContaining(message);
    }

    @Test
    @DisplayName("공백을 정리하고 빈 선택값은 null 로 바꾼다")
    void normalizes() {
        BannerRequest r = BannerRules.normalize(with("", "/products?x=1", "var(--color-accent)", T, null));
        assertThat(r.title()).isEqualTo("제목");
        assertThat(r.subtitle()).isNull();
        assertThat(r.imageUrl()).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "red", "#111111", "var(--color-primary)", "--color-accent", "var(--color-accent);x" })
    @DisplayName("목록에 없는 배경색은 거부한다 - 미정의 토큰은 배경을 투명하게 만든다")
    void rejectsUnknownColor(String color) {
        rejects(with(null, "/", color, null, null), "배경색");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", "products", "//evil.com", "/\\evil.com", "javascript:alert(1)", "http://posselect.com",
            "https://evilposselect.com", "https://posselect.com.evil.com", "https://a@posselect.com", "https:///x" })
    @DisplayName("사이트 밖으로 나가거나 렌더링을 깨는 연결 주소는 거부한다")
    void rejectsLink(String link) {
        rejects(with(null, link, "var(--color-accent)", null, null), "연결 주소");
    }

    @ParameterizedTest
    @ValueSource(strings = { "/", "/products/1", "https://product.posselect.com/products/1", "https://posselect.com" })
    @DisplayName("사이트 안 주소는 통과한다")
    void acceptsLink(String link) {
        assertThat(BannerRules.normalize(with(null, link, "var(--color-accent)", null, null)).link()).isEqualTo(link);
    }

    @ParameterizedTest
    @ValueSource(strings = { "https://cdn.example.com/a.png", "http://image.posselect.com/a.png", "/a.png" })
    @DisplayName("next/image 가 허용하지 않는 호스트의 이미지는 거부한다")
    void rejectsImage(String image) {
        rejects(with(image, "/", "var(--color-accent)", null, null), "이미지");
    }

    @Test
    @DisplayName("종료가 시작과 같거나 앞서면 거부한다")
    void rejectsPeriod() {
        rejects(with(null, "/", "var(--color-accent)", T, T), "노출 종료");
        rejects(with(null, "/", "var(--color-accent)", T, T.minusSeconds(1)), "노출 종료");
    }
}
