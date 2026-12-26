package com.yollo.TravelMate.domain.route.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.OptionalInt;

import org.junit.jupiter.api.Test;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.service.KakaoWalkwayService;

class WalkTimeClientTest {

    private static final GeoPoint ORIGIN = GeoPoint.of(37.5, 127.0);
    /** 위도 1도는 약 111,195m이므로 북쪽으로 약 670m. */
    private static final GeoPoint ABOUT_670_METERS_NORTH = GeoPoint.of(37.5 + 670 / 111_195.0, 127.0);

    private final KakaoWalkwayService kakao = mock(KakaoWalkwayService.class);
    private final List<WalkTimeProvider> providers =
            List.of(new KakaoWalkTimeProvider(kakao), new StraightLineWalkTimeProvider());

    @Test
    void 직선거리_방식은_카카오를_부르지_않고_우회를_더해_추정한다() {
        WalkTimeClient client = new WalkTimeClient(providers, WalkTimeProvider.Kind.STRAIGHT_LINE);

        // 670m × 1.3 ÷ 67m = 13분. 계산 오차로 한 단위 올라갈 수 있다.
        assertThat(client.fetchMinutes(ORIGIN, ABOUT_670_METERS_NORTH).getAsInt()).isBetween(13, 14);
        assertThat(client.fetchMinutes(ORIGIN, ORIGIN)).hasValue(0);
        verifyNoInteractions(kakao);
    }

    @Test
    void 카카오_방식은_카카오_결과를_그대로_준다() {
        when(kakao.fetchDurationMinutes(any())).thenReturn(OptionalInt.of(21), OptionalInt.empty());
        WalkTimeClient client = new WalkTimeClient(providers, WalkTimeProvider.Kind.KAKAO);

        assertThat(client.fetchMinutes(ORIGIN, ABOUT_670_METERS_NORTH)).hasValue(21);
        assertThat(client.fetchMinutes(ORIGIN, ABOUT_670_METERS_NORTH)).isEmpty();
    }

    @Test
    void 설정에_맞는_구현이_하나가_아니면_시작하지_않는다() {
        assertThatThrownBy(() -> new WalkTimeClient(List.of(), WalkTimeProvider.Kind.KAKAO))
                .isInstanceOf(IllegalStateException.class);
    }
}
