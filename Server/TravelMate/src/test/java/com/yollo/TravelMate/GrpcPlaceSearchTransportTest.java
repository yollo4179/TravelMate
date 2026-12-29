package com.yollo.TravelMate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.config.observability.SearchTracing;
import com.yollo.TravelMate.domain.place.client.GrpcPlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSearchQuery;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.grpc.search.v1.AreaType;
import com.yollo.TravelMate.grpc.search.v1.PlaceItem;
import com.yollo.TravelMate.grpc.search.v1.PlaceReviews;
import com.yollo.TravelMate.grpc.search.v1.PlaceReviewsRequest;
import com.yollo.TravelMate.grpc.search.v1.PlaceReviewsResponse;
import com.yollo.TravelMate.grpc.search.v1.PlaceTexts;
import com.yollo.TravelMate.grpc.search.v1.PlaceTextsRequest;
import com.yollo.TravelMate.grpc.search.v1.PlaceTextsResponse;
import com.yollo.TravelMate.grpc.search.v1.RecommendRequest;
import com.yollo.TravelMate.grpc.search.v1.RecommendResponse;
import com.yollo.TravelMate.grpc.search.v1.RecommendationSearchGrpc;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.api.OpenTelemetry;

import static com.yollo.TravelMate.SearchEvidenceFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** 프로세스 안 gRPC 서버를 상대로 요청 변환, 결과 검사, 오류 상태 전달을 확인한다. */
class GrpcPlaceSearchTransportTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<RecommendRequest> received = new AtomicReference<>();
    private Server server;
    private ManagedChannel channel;

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void sendsEveryFilterAndKeepsAbsentFieldsNullAndEvidenceExact() throws Exception {
        var evidence = chunk(mapper, ORIGINAL, WALK);
        var transport = transportAnswering(observer -> {
            observer.onNext(RecommendResponse.newBuilder()
                    .setCandidateCount(9)
                    .setRerankStatus("APPLIED")
                    .addItems(PlaceItem.newBuilder()
                            .setPlaceId(101)
                            .setRank(1)
                            .setName("A공원")
                            .setCategory("공원")
                            .setLatitude(35.8395)
                            .setSemanticScore(0.9)
                            .setEvidenceChunksJson(mapper.writeValueAsString(List.of(evidence))))
                    .build());
            observer.onCompleted();
        });

        List<PlaceSemanticSearchResult> results = transport.execute(query(new PlanContext.Area(
                PlanContext.AreaType.CIRCLE,
                new PlanContext.Coordinate(37.5547, 126.9707),
                1500,
                null
        )));

        RecommendRequest request = received.get();
        assertEquals("서울역 근처 공원", request.getQuery());
        assertFalse(request.hasSpokenQuery());
        assertEquals("서울", request.getFilters().getRegion());
        assertFalse(request.getFilters().hasCity());
        assertEquals(List.of(378L), request.getFilters().getExcludePlaceIdsList());
        assertEquals(AreaType.CIRCLE, request.getFilters().getArea().getType());
        assertEquals(1500, request.getFilters().getArea().getRadiusMeters());
        assertEquals(126.9707, request.getFilters().getArea().getCenter().getLon());
        assertEquals(com.yollo.TravelMate.grpc.search.v1.RankingMode.RERANKED, request.getRankingMode());
        assertEquals(5, request.getLimit());

        var result = results.get(0);
        assertEquals(101L, result.place().id());
        assertEquals("A공원", result.place().name());
        assertNull(result.place().description());
        assertNull(result.place().longitude());
        assertNull(result.rerankScore());
        assertEquals(0.9, result.place().similarity());
        assertEquals(evidence, result.evidenceChunks().get(0).toJson());
    }

    @Test
    void sendsTheOptionalSpokenQuerySeparatelyFromTheRoutedQuery() throws Exception {
        var transport = transportAnswering(observer -> {
            observer.onNext(RecommendResponse.getDefaultInstance());
            observer.onCompleted();
        });
        transport.execute(new PlaceSearchQuery(
                "조용한 숲",
                null,
                null,
                List.of(),
                null,
                5,
                null,
                RankingMode.RERANKED,
                List.of(),
                "새소리가 들리는 조용한 숲"
        ));
        assertEquals("조용한 숲", received.get().getQuery());
        assertEquals("새소리가 들리는 조용한 숲", received.get().getSpokenQuery());
    }

    @Test
    void serverStatusBecomesAnIllegalStateThatNamesTheCode() throws Exception {
        var transport = transportAnswering(observer -> observer.onError(Status.UNAVAILABLE.asRuntimeException()));

        var failure = assertThrows(IllegalStateException.class, () -> transport.execute(query(null)));

        assertTrue(failure.getMessage().contains("status=UNAVAILABLE"), failure.getMessage());
    }

    @Test
    void skippedRankIsRejectedLikeTheKafkaResult() throws Exception {
        var transport = transportAnswering(observer -> {
            observer.onNext(RecommendResponse.newBuilder()
                    .addItems(PlaceItem.newBuilder().setPlaceId(101).setRank(2).setSemanticScore(0.5).setEvidenceChunksJson("[]"))
                    .build());
            observer.onCompleted();
        });

        assertThrows(IllegalStateException.class, () -> transport.execute(query(null)));
    }

    private static PlaceSearchQuery query(PlanContext.Area area) {
        return new PlaceSearchQuery(
                "서울역 근처 공원",
                "서울",
                null,
                List.of("11110"),
                null,
                5,
                area,
                RankingMode.RERANKED,
                List.of(378L)
        );
    }

    @Test
    void placeTextsAreReadByPlace() throws Exception {
        assertEquals(
                Map.of(7L, List.of("설명", "후기"), 8L, List.of("설명", "후기")),
                transportAnswering(observer -> {}).placeTexts(List.of(7L, 8L))
        );
    }

    @Test
    void placeReviewsKeepTheirOrderAndAreCheckedLikeSearchEvidence() throws Exception {
        var reviews = transportAnswering(observer -> {}).placeReviews("걷기 좋은 곳", List.of(7L), 10);

        assertEquals(List.of(chunk(mapper, ORIGINAL, WALK)), reviews.get(7L).stream().map(SearchEvidenceChunk::toJson).toList());
    }

    private GrpcPlaceSearchTransport transportAnswering(ThrowingAnswer answer) throws Exception {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name)
                .directExecutor()
                .addService(new RecommendationSearchGrpc.RecommendationSearchImplBase() {
                    @Override
                    public void recommend(RecommendRequest request, StreamObserver<RecommendResponse> observer) {
                        received.set(request);
                        try {
                            answer.accept(observer);
                        } catch (Exception exception) {
                            observer.onError(exception);
                        }
                    }

                    @Override
                    public void getPlaceReviews(PlaceReviewsRequest request, StreamObserver<PlaceReviewsResponse> observer) {
                        assertEquals(List.of("걷기 좋은 곳", 10), List.of(request.getQuery(), request.getLimitPerPlace()));
                        observer.onNext(PlaceReviewsResponse.newBuilder().addAllPlaces(request.getPlaceIdsList().stream()
                                .map(id -> PlaceReviews.newBuilder().setPlaceId(id)
                                        .setEvidenceChunksJson("[" + chunk(mapper, ORIGINAL, WALK) + "]").build()).toList()).build());
                        observer.onCompleted();
                    }

                    @Override
                    public void getPlaceTexts(PlaceTextsRequest request, StreamObserver<PlaceTextsResponse> observer) {
                        observer.onNext(PlaceTextsResponse.newBuilder().addAllPlaces(request.getPlaceIdsList().stream()
                                .map(id -> PlaceTexts.newBuilder().setPlaceId(id).addTexts("설명").addTexts("후기").build()).toList()).build());
                        observer.onCompleted();
                    }
                })
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        var tracing = new SearchTracing(OpenTelemetry.noop().getTracer("test"));
        return new GrpcPlaceSearchTransport(channel, tracing, mapper, 10);
    }

    @FunctionalInterface
    private interface ThrowingAnswer {
        void accept(StreamObserver<RecommendResponse> observer) throws Exception;
    }
}
