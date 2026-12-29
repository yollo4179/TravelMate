package com.yollo.TravelMate.domain.place.client;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.config.observability.SearchTracing;
import com.yollo.TravelMate.domain.place.data.result.PlaceResult;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.grpc.search.v1.Area;
import com.yollo.TravelMate.grpc.search.v1.AreaType;
import com.yollo.TravelMate.grpc.search.v1.Coordinate;
import com.yollo.TravelMate.grpc.search.v1.Filters;
import com.yollo.TravelMate.grpc.search.v1.PlaceItem;
import com.yollo.TravelMate.grpc.search.v1.PlaceReviews;
import com.yollo.TravelMate.grpc.search.v1.PlaceReviewsRequest;
import com.yollo.TravelMate.grpc.search.v1.PlaceTexts;
import com.yollo.TravelMate.grpc.search.v1.PlaceTextsRequest;
import com.yollo.TravelMate.grpc.search.v1.RankingMode;
import com.yollo.TravelMate.grpc.search.v1.RecommendRequest;
import com.yollo.TravelMate.grpc.search.v1.RecommendResponse;
import com.yollo.TravelMate.grpc.search.v1.RecommendationSearchGrpc;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.StatusRuntimeException;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import jakarta.annotation.PreDestroy;

/**
 * 검색 서버(FastAPI)의 gRPC Recommend를 바로 호출하는 전달 방식.
 * Kafka와 달리 요청을 DB에 남기거나 큐에서 기다리지 않는다. 검색 서버가 꺼져 있으면 바로 실패한다.
 */
@Component
public class GrpcPlaceSearchTransport implements PlaceSearchTransport {

    private final ManagedChannel channel;
    private final RecommendationSearchGrpc.RecommendationSearchBlockingStub stub;
    private final SearchTracing searchTracing;
    private final ObjectMapper objectMapper;
    private final long deadlineSeconds;

    @Autowired
    public GrpcPlaceSearchTransport(
            SearchTracing searchTracing,
            ObjectMapper objectMapper,
            @Value("${travelmate.search.grpc-target:127.0.0.1:50051}") String target,
            @Value("${travelmate.search.grpc-deadline-seconds:60}") long deadlineSeconds
    ) {
        // 채널은 첫 호출 때 연결하므로, Kafka를 고른 환경에서 검색 서버가 없어도 시작은 실패하지 않는다.
        this(ManagedChannelBuilder.forTarget(target).usePlaintext().build(), searchTracing, objectMapper, deadlineSeconds);
    }

    /** 이미 만든 채널을 쓴다. 테스트의 프로세스 안 채널처럼 연결 방식을 바깥에서 정할 때 쓴다. */
    public GrpcPlaceSearchTransport(
            ManagedChannel channel,
            SearchTracing searchTracing,
            ObjectMapper objectMapper,
            long deadlineSeconds
    ) {
        this.channel = channel;
        this.stub = RecommendationSearchGrpc.newBlockingStub(channel);
        this.searchTracing = searchTracing;
        this.objectMapper = objectMapper;
        this.deadlineSeconds = deadlineSeconds;
    }

    @Override
    public boolean supports(Kind kind) {
        return kind == Kind.GRPC;
    }

    @Override
    public List<PlaceSemanticSearchResult> execute(PlaceSearchQuery query) {
        String requestId = UUID.randomUUID().toString();
        return searchTracing.trace("recommendation.grpc_call", () -> {
            Span span = Span.current();
            span.setAttribute("rpc.system", "grpc");
            span.setAttribute("rpc.service", RecommendationSearchGrpc.SERVICE_NAME);
            span.setAttribute("search.query", query.query());
            span.setAttribute("search.ranking_mode", query.rankingMode().name());
            span.setAttribute("search.limit", query.limit());
            try {
                RecommendResponse response = stub
                        .withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS)
                        .recommend(request(requestId, query));
                List<PlaceSemanticSearchResult> results = results(response.getItemsList());
                span.setAttribute("search.returned_count", results.size());
                span.setAttribute("reranking.status", response.getRerankStatus());
                return results;
            } catch (StatusRuntimeException exception) {
                throw new IllegalStateException(
                        "gRPC 추천 요청을 완료하지 못했습니다. requestId=" + requestId
                                + " status=" + exception.getStatus().getCode(),
                        exception
                );
            }
        });
    }

    @Override
    public Map<Long, List<String>> placeTexts(Collection<Long> placeIds) {
        return stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS)
                .getPlaceTexts(PlaceTextsRequest.newBuilder().addAllPlaceIds(placeIds).build())
                .getPlacesList().stream()
                .collect(Collectors.toMap(PlaceTexts::getPlaceId, place -> List.copyOf(place.getTextsList())));
    }

    @Override
    public Map<Long, List<SearchEvidenceChunk>> placeReviews(
            String query,
            Collection<Long> placeIds,
            int limitPerPlace
    ) {
        var request = PlaceReviewsRequest.newBuilder().setQuery(query).addAllPlaceIds(placeIds).setLimitPerPlace(limitPerPlace).build();
        return stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS)
                .getPlaceReviews(request)
                .getPlacesList().stream()
                .collect(Collectors.toMap(PlaceReviews::getPlaceId, place -> evidence(place.getEvidenceChunksJson())));
    }

    @PreDestroy
    void close() throws InterruptedException {
        channel.shutdown().awaitTermination(5, TimeUnit.SECONDS);
    }

    private static RecommendRequest request(String requestId, PlaceSearchQuery query) {
        Filters.Builder filters = Filters.newBuilder()
                .addAllExcludePlaceIds(query.excludePlaceIds())
                .addAllLegalDistrictCodes(query.legalDistrictCodes());
        if (query.region() != null) filters.setRegion(query.region());
        if (query.city() != null) filters.setCity(query.city());
        if (query.category() != null) filters.setCategory(query.category());
        if (query.area() != null) filters.setArea(area(query.area()));
        RecommendRequest.Builder request = RecommendRequest.newBuilder()
                .setRequestId(requestId)
                .setQuery(query.query())
                .setFilters(filters)
                .setRankingMode(RankingMode.valueOf(query.rankingMode().name()))
                .setLimit(query.limit());
        if (query.spokenQuery() != null && !query.spokenQuery().isBlank()) {
            request.setSpokenQuery(query.spokenQuery());
        }
        W3CTraceContextPropagator.getInstance().inject(Context.current(), request, (carrier, key, value) -> {
            if ("traceparent".equals(key)) carrier.setTraceparent(value);
            if ("tracestate".equals(key)) carrier.setTracestate(value);
        });
        return request.build();
    }

    private static Area area(PlanContext.Area area) {
        Area.Builder builder = Area.newBuilder().setType(AreaType.valueOf(area.type().name()));
        if (area.center() != null) {
            builder.setCenter(Coordinate.newBuilder().setLat(area.center().lat()).setLon(area.center().lon()));
        }
        if (area.radiusMeters() != null) builder.setRadiusMeters(area.radiusMeters());
        return builder.build();
    }

    /** Kafka 결과와 같은 규칙으로 검사한다: 순위는 1부터 빠짐없이, 장소는 한 번씩, 점수는 유한한 값. */
    private List<PlaceSemanticSearchResult> results(List<PlaceItem> items) {
        List<PlaceSemanticSearchResult> results = IntStream.range(0, items.size())
                .mapToObj(index -> result(items.get(index), index + 1))
                .toList();
        if (results.stream().map(result -> result.place().id()).distinct().count() != results.size()) {
            throw new IllegalStateException("추천 결과에 같은 장소가 두 번 들어 있습니다.");
        }
        return results;
    }

    private PlaceSemanticSearchResult result(PlaceItem item, int expectedRank) {
        if (item.getPlaceId() < 0 || item.getRank() != expectedRank) {
            throw new IllegalStateException("추천 결과의 ID 또는 순위가 올바르지 않습니다.");
        }
        if (!Double.isFinite(item.getSemanticScore()) || (item.hasRerankScore() && !Double.isFinite(item.getRerankScore()))) {
            throw new IllegalStateException("추천 결과에 유효하지 않은 점수가 포함되어 있습니다.");
        }
        PlaceResult place = new PlaceResult(
                item.getPlaceId(),
                present(item.hasName(), item::getName),
                present(item.hasDescription(), item::getDescription),
                present(item.hasRegion(), item::getRegion),
                present(item.hasCity(), item::getCity),
                present(item.hasCategory(), item::getCategory),
                present(item.hasSourceCategory(), item::getSourceCategory),
                present(item.hasLatitude(), item::getLatitude),
                present(item.hasLongitude(), item::getLongitude),
                item.getSemanticScore(),
                present(item.hasTourContentId(), item::getTourContentId),
                present(item.hasImageUrl(), item::getImageUrl),
                present(item.hasHomepageUrl(), item::getHomepageUrl)
        );
        Float rerankScore = item.hasRerankScore() ? (float) item.getRerankScore() : null;
        return new PlaceSemanticSearchResult(place, rerankScore, evidence(item.getEvidenceChunksJson()));
    }

    private List<SearchEvidenceChunk> evidence(String json) {
        try {
            return SearchEvidenceChunk.parse(objectMapper.readTree(json));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("추천 결과의 근거 청크 JSON을 읽지 못했습니다.", exception);
        }
    }

    private static <T> T present(boolean has, Supplier<T> value) {
        return has ? value.get() : null;
    }
}
