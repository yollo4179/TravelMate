package com.yollo.TravelMate.domain.route.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.OptionalInt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.yollo.TravelMate.domain.route.data.enums.TransportRouteStatus;
import com.yollo.TravelMate.domain.route.data.enums.TransportRouteType;
import com.yollo.TravelMate.domain.route.data.enums.TransportStepType;
import com.yollo.TravelMate.domain.route.data.enums.WalkwayRoutePreference;
import com.yollo.TravelMate.domain.route.data.enums.WalkwayRouteStatus;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoTransportRouteResponseDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoWalkwayRouteResponseDto;
import com.yollo.TravelMate.domain.route.service.KakaoTransportService;
import com.yollo.TravelMate.domain.route.service.KakaoWalkwayService;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;

class KakaoRouteClientTest {

    private static final String BASE_URL = "https://dapi.kakao.test";
    private static final String TEST_KEY = "test-rest-key";

    private static final GeoPoint ORIGIN = new GeoPoint(37.394776627382875, 127.11119669891646, "판교역");
    private static final GeoPoint DESTINATION = GeoPoint.of(37.40205604363057, 127.10822559530367);

    private static final String WALK_OK = """
            {"status":"OK","route":{
              "properties":{"totalDistance":1025,"totalTime":914,"landingUrl":"https://map.kakao.com/walk"},
              "legs":[{"properties":{"distance":1025,"time":914},
                "steps":[{"properties":{"distance":120,"guidance":"직진","time":100,"x":127.1111,"y":37.3947},
                          "path":{"points":[[127.1111,37.3947],[127.1112,37.3950]]}}]}]}}
            """;

    private static final String TRANSPORT_OK = """
            {"status":"OK",
             "properties":{"total":2,"bus":1,"subway":1,"busAndSubway":0,"landingURL":"https://map.kakao.com/link/by/traffic/x"},
             "routes":[
               {"properties":{"type":"BUS","totalDistance":5013,"totalTime":2115,"transfers":0,"fare":{"value":1350}},
                "steps":[{"properties":{"guidance":"마을 76 (판교역동편 > 성남시청전면)","type":"BUS","distance":4127,"time":1158,
                          "stops":[{"name":"판교역동편"},{"name":"성남시청전면"}],
                          "vehicles":[{"name":"76","type":"마을"}]},
                          "path":{"points":[[127.11316378,37.3948816],[127.11312974,37.39488161]]}}]},
               {"properties":{"type":"SUBWAY","totalDistance":6100,"totalTime":1501,"transfers":1,"fare":{"value":1550,"min":1450,"max":1650}},
                "steps":[{"properties":{"guidance":"판교역까지 도보","type":"WALKING","distance":200,"time":181}}]}]}
            """;

    private MockRestServiceServer server;
    private KakaoRouteClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        KakaoRoutingGateway gateway = new KakaoRoutingGateway(builder, BASE_URL, TEST_KEY);
        client = new KakaoRouteClient(new KakaoWalkwayService(gateway), new KakaoTransportService(gateway));
    }

    private static RouteRequestDto request() {
        return RouteRequestDto.builder().origin(ORIGIN).destination(DESTINATION).build();
    }

    @Test
    @DisplayName("도보: 경도를 x, 위도를 y로 보내고 결과 스키마로 바꾼다")
    void walkway_route() {
        server.expect(requestTo(startsWith(BASE_URL + "/v2/routing/walk")))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "KakaoAK " + TEST_KEY))
                .andExpect(queryParam("start_x", String.valueOf(ORIGIN.longitude())))
                .andExpect(queryParam("start_y", String.valueOf(ORIGIN.latitude())))
                .andExpect(queryParam("end_x", String.valueOf(DESTINATION.longitude())))
                .andExpect(queryParam("end_y", String.valueOf(DESTINATION.latitude())))
                .andExpect(queryParam("route_mode", "ACCESSIBLE"))
                .andRespond(withSuccess(WALK_OK, MediaType.APPLICATION_JSON));

        KakaoWalkwayRouteResponseDto route = client.fetchWalkwayRoute(RouteRequestDto.builder()
                .origin(ORIGIN)
                .destination(DESTINATION)
                .walkwayPreference(WalkwayRoutePreference.ACCESSIBLE)
                .build());

        assertThat(route.status()).isEqualTo(WalkwayRouteStatus.OK);
        assertThat(route.distanceMeters()).isEqualTo(1025);
        assertThat(route.durationSeconds()).isEqualTo(914);
        assertThat(route.durationMinutes()).isEqualTo(16);
        KakaoWalkwayRouteResponseDto.Step step = route.legs().get(0).steps().get(0);
        assertThat(step.guidance()).isEqualTo("직진");
        assertThat(step.path()).containsExactly(List.of(127.1111, 37.3947), List.of(127.1112, 37.3950));
        server.verify();
    }

    @Test
    @DisplayName("도보 분: 914초는 16분으로 올림한다")
    void walkway_minutes() {
        server.expect(requestTo(startsWith(BASE_URL + "/v2/routing/walk")))
                .andRespond(withSuccess(WALK_OK, MediaType.APPLICATION_JSON));

        assertThat(client.fetchWalkwayMinutes(request())).hasValue(16);
    }

    @Test
    @DisplayName("도보: 경로 없음 상태는 예외가 아니라 빈 분과 status로 돌려준다")
    void walkway_not_found() {
        server.expect(requestTo(startsWith(BASE_URL)))
                .andRespond(withSuccess("{\"status\":\"TOO_FAR_AWAY\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith(BASE_URL)))
                .andRespond(withSuccess("{\"status\":\"TOO_FAR_AWAY\"}", MediaType.APPLICATION_JSON));

        KakaoWalkwayRouteResponseDto route = client.fetchWalkwayRoute(request());
        assertThat(route.found()).isFalse();
        assertThat(route.status()).isEqualTo(WalkwayRouteStatus.TOO_FAR_AWAY);
        assertThat(route.durationMinutes()).isNull();
        assertThat(client.fetchWalkwayMinutes(request())).isEqualTo(OptionalInt.empty());
    }

    @Test
    @DisplayName("도보: 경유지는 쉼표로 이어 via_x, via_y로 보낸다")
    void walkway_waypoints() {
        server.expect(requestTo(startsWith(BASE_URL)))
                .andExpect(queryParam("via_x", "127.1,127.2"))
                .andExpect(queryParam("via_y", "37.1,37.2"))
                .andRespond(withSuccess("{\"status\":\"SAME_POINT\"}", MediaType.APPLICATION_JSON));

        client.fetchWalkwayRoute(RouteRequestDto.builder()
                .origin(ORIGIN)
                .destination(DESTINATION)
                .waypoints(List.of(GeoPoint.of(37.1, 127.1), GeoPoint.of(37.2, 127.2)))
                .build());

        server.verify();
    }

    @Test
    @DisplayName("대중교통: 후보 경로·단계·정류장·노선·요금을 결과 스키마로 바꾼다")
    void transport_route() {
        server.expect(requestTo(startsWith(BASE_URL + "/v2/routing/publictraffic")))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "KakaoAK " + TEST_KEY))
                .andExpect(queryParam("start_x", String.valueOf(ORIGIN.longitude())))
                .andExpect(queryParam("end_y", String.valueOf(DESTINATION.latitude())))
                .andRespond(withSuccess(TRANSPORT_OK, MediaType.APPLICATION_JSON));

        KakaoTransportRouteResponseDto result = client.fetchTransportRoute(request());

        assertThat(result.status()).isEqualTo(TransportRouteStatus.OK);
        assertThat(result.landingUrl()).isEqualTo("https://map.kakao.com/link/by/traffic/x");
        assertThat(result.totalRouteCount()).isEqualTo(2);
        assertThat(result.routes()).hasSize(2);

        KakaoTransportRouteResponseDto.Route bus = result.routes().get(0);
        assertThat(bus.type()).isEqualTo(TransportRouteType.BUS);
        assertThat(bus.durationMinutes()).isEqualTo(36);
        assertThat(bus.fareWon()).isEqualTo(1350);
        KakaoTransportRouteResponseDto.Step busStep = bus.steps().get(0);
        assertThat(busStep.type()).isEqualTo(TransportStepType.BUS);
        assertThat(busStep.stopNames()).containsExactly("판교역동편", "성남시청전면");
        assertThat(busStep.vehicles()).containsExactly(new KakaoTransportRouteResponseDto.Vehicle("마을", "76"));

        KakaoTransportRouteResponseDto.Route subway = result.routes().get(1);
        assertThat(subway.transfers()).isEqualTo(1);
        assertThat(subway.fareMin()).isEqualTo(1450);
        assertThat(subway.steps().get(0).type()).isEqualTo(TransportStepType.WALKING);
        assertThat(result.fastestRoute()).contains(subway);
        server.verify();
    }

    @Test
    @DisplayName("대중교통 분: 후보 중 가장 빠른 경로(1501초 → 26분)를 쓴다")
    void transport_minutes() {
        server.expect(requestTo(startsWith(BASE_URL + "/v2/routing/publictraffic")))
                .andRespond(withSuccess(TRANSPORT_OK, MediaType.APPLICATION_JSON));

        assertThat(client.fetchTransportMinutes(request())).hasValue(26);
    }

    @Test
    @DisplayName("대중교통: 경로 없음 상태는 빈 분과 status로 돌려준다")
    void transport_not_found() {
        server.expect(requestTo(startsWith(BASE_URL)))
                .andRespond(withSuccess("{\"status\":\"STARTNODES_NULL\"}", MediaType.APPLICATION_JSON));

        KakaoTransportRouteResponseDto result = client.fetchTransportRoute(request());
        assertThat(result.found()).isFalse();
        assertThat(result.status()).isEqualTo(TransportRouteStatus.STARTNODES_NULL);
        assertThat(result.routes()).isEmpty();
    }

    @Test
    @DisplayName("대중교통: 경유지가 있으면 API를 부르지 않고 막는다")
    void transport_rejects_waypoints() {
        server.expect(never(), requestTo(startsWith(BASE_URL)));

        assertThatThrownBy(() -> client.fetchTransportRoute(RouteRequestDto.builder()
                .origin(ORIGIN)
                .destination(DESTINATION)
                .waypoints(List.of(GeoPoint.of(37.1, 127.1)))
                .build()))
                .isInstanceOfSatisfying(ErrorCodeException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(RouteErrorCode.INVALID_REQUEST));
        server.verify();
    }

    @Test
    @DisplayName("쿼터 초과(400, code -10)는 ROUTE_QUOTA_EXCEEDED로 구분한다")
    void quota_exceeded() {
        server.expect(requestTo(startsWith(BASE_URL)))
                .andRespond(withBadRequest()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":-10,\"msg\":\"API limit has been exceeded.\"}"));

        assertThatThrownBy(() -> client.fetchWalkwayRoute(request()))
                .isInstanceOfSatisfying(ErrorCodeException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(RouteErrorCode.QUOTA_EXCEEDED));
    }

    @Test
    @DisplayName("경유지 6개 이상, 범위 밖 좌표는 호출 전에 막는다")
    void request_validation() {
        List<GeoPoint> sixWaypoints = List.of(
                GeoPoint.of(37.1, 127.1), GeoPoint.of(37.2, 127.2), GeoPoint.of(37.3, 127.3),
                GeoPoint.of(37.4, 127.4), GeoPoint.of(37.5, 127.5), GeoPoint.of(37.6, 127.6));

        assertThatThrownBy(() -> RouteRequestDto.builder()
                .origin(ORIGIN).destination(DESTINATION).waypoints(sixWaypoints).build())
                .isInstanceOf(ErrorCodeException.class);
        assertThatThrownBy(() -> GeoPoint.of(127.0, 37.0))
                .isInstanceOf(ErrorCodeException.class);
        assertThatThrownBy(() -> GeoPoint.of(Double.NaN, 127.0))
                .isInstanceOf(ErrorCodeException.class);
    }
}
