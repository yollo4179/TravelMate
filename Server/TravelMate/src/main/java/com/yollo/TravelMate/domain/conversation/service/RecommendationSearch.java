package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.SearchModule;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.Prepared;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.State;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.conversation.tool.PlaceSearchCriteriaResolver.Resolved;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Item;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.WalkablePlaceRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;

/** 추천할 후보를 찾는다. 말에 위치가 있으면 그 기준과 범위로, 없으면 앱에서 고른 필터로 찾는다. */
@Component
public class RecommendationSearch {

    public enum QueryMode { ROUTED, ROUTED_AND_SPOKEN }

    private static final String CONTENT_TYPE = "관광지";
    private static final Pattern COORDINATES = Pattern.compile(
            "[-+]?\\d{1,3}\\.\\d+\\s*[,;]\\s*[-+]?\\d{1,3}\\.\\d+");
    private static final Pattern LOCATION_PARTICLES = Pattern.compile("(?<!\\S)(구)?(에서|에서는|에|에는|의|으로|로)(?=\\s|$)");
    private static final PlaceSearchContext NO_FILTERS = new PlaceSearchContext(null, null, null, List.of(), null);
    /** 위치를 묻는 말에 역 이름으로만 한 답: "서울역", "음... 서울역이요". */
    private static final Pattern STATION_ANSWER = Pattern.compile(
            "(?:(?:음+|어+|아+|그럼|그러면)[\\s.,…~!]+)?(?<station>[가-힣A-Za-z0-9]{1,20}역)(?:\\s*(?:이요|요|이에요|예요|입니다|이야|쪽|근처|으로))*[\\s.!~]*");
    /** 문장 어디에서든 "서울역 근처"라고 말한 것. "이 지역 근처"의 지역은 역 이름이 아니다. */
    private static final Pattern NEAR_STATION = Pattern.compile(
            "(?<![가-힣A-Za-z0-9])(?!(?:지역|구역|전역|영역|권역)\\s*(?:근처|주변|인근|쪽))(?<station>[가-힣A-Za-z0-9]{1,20}역)\\s*(?:근처|주변|인근|쪽)");
    private static final Pattern SAYS_HERE = Pattern.compile("(^|\\s)(내|나|제|저)(\\s|한테|랑)|지금|현재|여기|이\\s*(근처|주변)|^(근처|주변)");

    private final LocationQueryParser parser;
    private final LocationSearchService locations;
    private final ConversationEvidencePreparation evidence;
    private final PlaceConversationEvidence themes;
    private final ConversationSearchPipeline pipeline;
    private final ConversationToolRegistry registry;
    private final PlaceCardRepository cards;
    private final VisitClosures closures;
    private final WalkablePlaceRepository walkable;
    private final RepeatedQuestions repeated;
    private final ObjectMapper mapper;
    private final QueryMode queryMode;

    public RecommendationSearch(
            LocationQueryParser parser,
            LocationSearchService locations,
            ConversationEvidencePreparation evidence,
            PlaceConversationEvidence themes,
            ConversationSearchPipeline pipeline,
            ConversationToolRegistry registry,
            PlaceCardRepository cards,
            VisitClosures closures,
            WalkablePlaceRepository walkable,
            RepeatedQuestions repeated,
            ObjectMapper mapper,
            @Value("${travelmate.search.query-mode:ROUTED}") QueryMode queryMode
    ) {
        this.parser = parser;
        this.locations = locations;
        this.evidence = evidence;
        this.themes = themes;
        this.pipeline = pipeline;
        this.registry = registry;
        this.cards = cards;
        this.closures = closures;
        this.walkable = walkable;
        this.repeated = repeated;
        this.mapper = mapper;
        this.queryMode = queryMode;
    }

    /**
     * @param location 위치로 찾지 않았으면 null
     * @param walkableOnly 몸 상태를 말해 다닐 수 있다고 적힌 곳에서만 찾았는가
     * @param unusableSentences 장소마다 근거로 쓰지 않을 문장을 찾는 규칙. 지금은 맞지 않는 소개, 가려는 날 멈춘 시설, 좁혀 찾을 때는 분류 이름만 있는 문장
     * @param similarTypes 말한 종류 대신 비슷한 종류를 찾았으면 그 종류, 아니면 빈 목록
     */
    public record Found(
            Prepared prepared,
            LocationGuide location,
            boolean walkableOnly,
            Map<Long, Pattern> unusableSentences,
            List<String> similarTypes
    ) {
        public Found(
                Prepared prepared,
                LocationGuide location,
                boolean walkableOnly,
                Map<Long, Pattern> unusableSentences
        ) {
            this(prepared, location, walkableOnly, unusableSentences, List.of());
        }
    }

    /**
     * 말을 위치, 범위, 찾을 조건으로 나눈다. 말하지 않은 것은 이어지는 말일 때만 앞 추천에서 가져온다.
     *
     * @param previous 앞 추천의 조건, 없으면 null
     */
    public LocationQuery understand(
            String userUid,
            ConversationRequest request,
            String query,
            SearchMemory previous
    ) {
        LocationQuery before = previous == null ? null : previous.wanted();
        Integer chosenRadius = request.location() == null ? null : request.location().radiusMeters();
        boolean repeated = before != null && request.location().previous().use().keepsWanted();
        LocationQuery wanted = repeated ? repeated(before, request.location().previous().use()) : continued(request, spoken(userUid, request, locationRequest(request), query, before), query, before);
        return chosenRadius == null ? wanted : new LocationQuery(
                wanted.semanticQuery(),
                wanted.location(),
                LocationQuery.Range.within(chosenRadius),
                wanted.excludePlaceNames()
        );
    }

    private static LocationQuery repeated(
            LocationQuery before,
            PreviousUse use
    ) {
        if (use != PreviousUse.WHOLE_REGION) return before;
        return new LocationQuery(
                before.semanticQuery(),
                new LocationQuery.Location(LocationType.NONE, null, null),
                new LocationQuery.Range(null, null, null, null),
                before.excludePlaceNames()
        );
    }

    /** 이 조건으로 찾을 수 있는 장소 수. 검색 서버와 LLM을 부르지 않는다. */
    long count(
            ConversationRequest request,
            LocationQuery wanted
    ) {
        return locations.count(wanted, locationRequest(request), request.searchContext() == null ? null : request.searchContext().area());
    }

    private LocationQuery continued(
            ConversationRequest request,
            LocationQuery spoken,
            String query,
            LocationQuery before
    ) {
        // "강남역 쪽은?"처럼 위치만 바꾼 말이면 찾을 조건과 범위는 앞에서 말한 그대로다.
        boolean onlyLocation = before != null && FollowUpWords.saysNoCondition(without(request.message(), spoken.location()));
        boolean sameAnchor = before != null && before.location().equals(spoken.location());
        boolean keepsRange = (onlyLocation || sameAnchor) && !spoken.range().isSpoken() && locations.canKeepRange(before);
        return new LocationQuery(
                onlyLocation ? before.semanticQuery() : wantedPlace(spoken, query),
                spoken.location(),
                keepsRange ? before.range() : spoken.range(),
                spoken.excludePlaceNames()
        );
    }

    /**
     * @param wanted understand가 나눠 담은 조건
     * @param walkableOnly 후보를 찾기 전에 다닐 수 있다고 적힌 곳만 남긴다
     */
    public Found execute(
            String userUid,
            UUID turnKey,
            ConversationRequest request,
            String query,
            LocationQuery wanted,
            boolean walkableOnly
    ) {
        VisitClosures.Closed closed = closures.execute(request);
        ConversationRequest open = request.withExcludedPlaces(closed.placeIds())
                .withExcludedPlaces(walkableOnly ? walkable.findUnconfirmedIds() : List.of());
        String spokenQuery = spokenQuery(request, wanted);
        if (wanted.location().type() == LocationType.NONE) {
            // 구에서 찾을 때 이름으로 뺀 곳은 전체로 넓혀도 뺀다.
            if (request.location() != null && request.location().previous() != null && request.location().previous().use().isSearchOption()) {
                open = open.withExcludedPlaces(locations.named(wanted.excludePlaceNames()));
            }
            Prepared prepared = spokenQuery == null
                    ? evidence.prepare(userUid, turnKey, open.withMessage(query), registry)
                    : evidence.prepare(userUid, turnKey, open.withMessage(query), registry, spokenQuery);
            return withCardDetails(prepared, null, closed, walkableOnly);
        }
        LocationSearchRequest locationRequest = locationRequest(open).toBuilder().resultCount(themes.candidates()).build();
        String searchText = themes.query(request.withMessage(wanted.semanticQuery()));
        var criteria = new LocationQuery(searchText, wanted.location(), wanted.range(), wanted.excludePlaceNames());
        LocationSearchResponse response = spokenQuery == null
                ? locations.search(criteria, locationRequest)
                : locations.search(criteria, locationRequest, spokenQuery);
        return withCardDetails(prepared(searchText, locationRequest, response), LocationGuide.of(response), closed, walkableOnly);
    }

    /**
     * 위치를 묻는 말에 "서울역"이라고만 답하면 위치 분석은 앞 대화를 몰라 위치가 없다고 본다. 그러면 전체 지역을 찾게 되므로
     * 라우터가 앞 대화를 이어 만든 검색어에서 한 번 더 찾는다. 그래도 놓친 역 이름은 말에서 그대로 읽는다. "서울에서"처럼 시·도 전체를 말했으면 위치 없이 찾는 것이 맞다.
     */
    private LocationQuery spoken(
            String userUid,
            ConversationRequest request,
            LocationSearchRequest locationRequest,
            String query,
            LocationQuery before
    ) {
        String message = request.message().strip();
        LocationQuery spoken = withoutWholeRegion(parsed(userUid, request, locationRequest));
        if (keepsAnchor(request, spoken, before)) return at(spoken, before.location());
        if (spoken.location().type() != LocationType.NONE) return spoken;
        Matcher near = NEAR_STATION.matcher(message);
        if (near.find()) return at(spoken, station(near));
        if (request.history().isEmpty() || Arrays.stream(message.split("\\s+")).anyMatch(locations::isWholeRegion)) return spoken;
        LocationQuery inContext = withoutWholeRegion(parsed(userUid, request, locationRequest.toBuilder().message(query).build()));
        Matcher answer = STATION_ANSWER.matcher(message);
        return inContext.location().type() == LocationType.NONE && answer.matches() ? at(inContext, station(answer)) : inContext;
    }

    private LocationQuery parsed(
            String userUid,
            ConversationRequest request,
            LocationSearchRequest asked
    ) {
        return parser.execute(asked, repeated.answer(userUid, request, parser.promptSha256(), parser.input(asked)));
    }

    /**
     * 앞 추천에서 일부만 바꾸는 말은 위치를 말하지 않으면 앞 기준을 쓴다. "1.5km 안으로 찾아줘"처럼 범위만 말하면
     * 위치 분석은 현재 위치로 보는데, 앞에 기준이 있으면 그곳에서 잰 거리다.
     */
    private static boolean keepsAnchor(
            ConversationRequest request,
            LocationQuery spoken,
            LocationQuery before
    ) {
        if (before == null || spoken.excludePlaceNames().stream().anyMatch(name -> name.equals(before.location().name()))) return false;
        boolean keepsLocation = request.location().previous().use() == PreviousUse.KEEP_LOCATION;
        if (spoken.location().type() == LocationType.NONE) return keepsLocation;
        return spoken.location().type() == LocationType.CURRENT_LOCATION && before.location().type().hasRadius()
                && !SAYS_HERE.matcher(request.message()).find();
    }

    private static String without(
            String message,
            LocationQuery.Location location
    ) {
        return Stream.of(location.name(), location.city()).filter(Objects::nonNull).reduce(message, (text, name) -> text.replace(name, " "));
    }

    String spokenQuery(ConversationRequest request, LocationQuery wanted) {
        if (queryMode != QueryMode.ROUTED_AND_SPOKEN) return null;
        String message = without(COORDINATES.matcher(request.message()).replaceAll(" "), wanted.location());
        if (request.searchContext() != null) {
            var filters = request.searchContext();
            message = without(message, new LocationQuery.Location(LocationType.NONE, filters.region(), filters.city()));
        }
        if (wanted.location().type() == LocationType.NONE) {
            message = Arrays.stream(message.split("\\s+"))
                    .filter(word -> !word.isBlank() && !locations.isWholeRegion(word))
                    .collect(Collectors.joining(" "));
        }
        String withoutRange = AppliedConditions.RANGE.matcher(message).replaceAll(" ");
        String cleaned = FollowUpWords.withoutNear(LOCATION_PARTICLES.matcher(withoutRange).replaceAll(" "));
        return cleaned.isBlank() || FollowUpWords.saysNoCondition(cleaned) ? null : cleaned;
    }

    private static LocationQuery.Location station(Matcher said) {
        return new LocationQuery.Location(LocationType.NAMED_PLACE, said.group("station"), null);
    }

    private LocationQuery withoutWholeRegion(LocationQuery spoken) {
        var location = spoken.location();
        boolean wholeRegion = location.type() == LocationType.NAMED_PLACE && locations.isWholeRegion(location.name())
                || location.type() == LocationType.ADMIN_AREA && locations.isWholeRegion(location.city());
        return wholeRegion ? at(spoken, new LocationQuery.Location(LocationType.NONE, null, null)) : spoken;
    }

    private static LocationQuery at(
            LocationQuery spoken,
            LocationQuery.Location location
    ) {
        return new LocationQuery(spoken.semanticQuery(), location, spoken.range(), spoken.excludePlaceNames());
    }

    /** 카드에 보일 원본 소개와 방문 조건을 붙인다. LLM에 주는 modelData는 바꾸지 않는다. */
    private Found withCardDetails(
            Prepared prepared,
            LocationGuide location,
            VisitClosures.Closed closed,
            boolean walkableOnly
    ) {
        if (prepared.result() == null || prepared.result().type() != ResultType.PLACES) return new Found(prepared, location, walkableOnly, Map.of());
        List<ObjectNode> shown = StreamSupport.stream(prepared.result().publicData().spliterator(), false).map(ObjectNode.class::cast).toList();
        Map<Long, PlaceCard> details = cards.findByIds(shown.stream().map(card -> card.path("placeId").asLong()).toList());
        shown.stream().filter(card -> details.containsKey(card.path("placeId").asLong())).forEach(card -> {
            PlaceCard detail = details.get(card.path("placeId").asLong());
            card.put("description", detail.introduction()).set("visitCondition", mapper.valueToTree(detail.visitCondition()));
        });
        shown.forEach(card -> card.put("closingNotice", closed.notices().get(card.path("placeId").asLong())));
        if (walkableOnly) showWalkableFacts(shown);
        Map<Long, Pattern> unusable = new HashMap<>(closed.sentences());
        details.values().stream().filter(detail -> detail.outdatedSentence() != null).forEach(detail ->
                unusable.merge(detail.placeId(), Pattern.compile(Pattern.quote(detail.outdatedSentence())), VisitClosures::either));
        if (walkableOnly) details.values().forEach(detail -> unusable.merge(detail.placeId(), categoryOnly(detail.sourceCategory()), VisitClosures::either));
        return new Found(prepared, location, walkableOnly, Map.copyOf(unusable));
    }

    /** 소개 글은 "관광지. 고궁."처럼 분류로 시작한다. 볼거리를 말한 문장이 아니므로 추천 이유가 될 수 없다. */
    static Pattern categoryOnly(String sourceCategory) {
        return Pattern.compile("^\\s*(?:%s|%s)[\\s.]*$".formatted(CONTENT_TYPE, Pattern.quote(Objects.requireNonNullElse(sourceCategory, CONTENT_TYPE))));
    }

    /** 근거가 없는 곳이 섞였으면 추천하지 않고 실패시킨다. */
    private void showWalkableFacts(List<ObjectNode> shown) {
        var facts = walkable.findAll();
        shown.forEach(card -> card.put("walkableFact", Optional.ofNullable(facts.get(card.path("placeId").asLong()))
                .orElseThrow(() -> new IllegalStateException("다닐 수 있다는 근거가 없는 장소가 후보에 있음")).cardText()));
    }

    /** 위치와 범위는 그대로 두고 찾을 조건만 바꾼 검색 문장으로 갈아 끼운다. */
    static LocationQuery wanting(
            LocationQuery wanted,
            String query
    ) {
        var withoutFeature = new LocationQuery(LocationQueryParser.NO_FEATURE, wanted.location(), wanted.range(), wanted.excludePlaceNames());
        return new LocationQuery(wantedPlace(withoutFeature, query), wanted.location(), wanted.range(), wanted.excludePlaceNames());
    }

    /**
     * 위치 분석은 "부모님과 갈 곳" 같은 말을 특징이 없다고 볼 때가 있다. 그대로 찾으면 조건이 사라지므로
     * 라우터가 뽑은 검색어를 쓰되, 이미 원이나 구로 적용한 기준 이름은 뺀다.
     */
    static String wantedPlace(
            LocationQuery spoken,
            String routedQuery
    ) {
        if (!spoken.semanticQuery().equals(LocationQueryParser.NO_FEATURE)) return spoken.semanticQuery();
        String wanted = FollowUpWords.withoutNear(without(routedQuery, spoken.location()));
        return wanted.isEmpty() ? LocationQueryParser.NO_FEATURE : wanted;
    }

    private static LocationSearchRequest locationRequest(ConversationRequest request) {
        PlaceSearchContext filters = request.searchContext() == null ? NO_FILTERS : request.searchContext();
        SearchLocation sent = request.location() == null ? SearchLocation.NONE : request.location();
        return LocationSearchRequest.builder()
                .message(request.message())
                .region(filters.region())
                .city(filters.city())
                .category(filters.category())
                .excludePlaceIds(filters.excludePlaceIds())
                .currentLocation(sent.currentPoint())
                .selectedPlaceId(sent.selectedPlaceId())
                .kakaoPlaceId(sent.kakaoPlaceId())
                .radiusMeters(sent.radiusMeters())
                .build();
    }

    private Prepared prepared(
            String searchText,
            LocationSearchRequest request,
            LocationSearchResponse response
    ) {
        // 검색 조건은 관측 기록과 LLM 입력에 들어가므로 원의 중심은 넣지 않는다.
        var criteria = new PlaceSearchRequest(
                searchText,
                request.region(),
                request.city(),
                request.category(),
                request.excludePlaceIds(),
                null,
                request.resultCount(),
                RankingMode.RERANKED
        );
        ConversationTool.Result found = pipeline.evidence(new SearchModule.Batch(
                new Resolved(criteria, Map.of()),
                response.results().stream().map(Item::place).toList()
        ));
        // 현재 위치에서 잰 거리를 여러 개 저장하면 좌표를 되짚을 수 있어 앱이 자기 좌표로 계산한다.
        // 카카오 좌표도 마찬가지라 KakaoAnchorDetails가 결과를 읽을 때 채운다.
        if (response.appliedLocation() != null && response.appliedLocation().type() != LocationType.CURRENT_LOCATION && response.kakaoAnchor() == null) {
            for (int index = 0; index < response.results().size(); index++) {
                Item item = response.results().get(index);
                ((ObjectNode) found.publicData().get(index))
                        .put("distanceMeters", item.distanceMeters())
                        .put("walkMinutes", item.estimatedWalkMinutes());
            }
        }
        return new Prepared(response.results().isEmpty() ? State.EMPTY : State.READY, ConversationTool.Name.SEARCH_PLACES, found);
    }
}
