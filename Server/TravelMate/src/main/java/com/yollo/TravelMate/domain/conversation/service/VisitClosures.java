package com.yollo.TravelMate.domain.conversation.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryMessage;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryRole;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure.Scope;
import com.yollo.TravelMate.domain.place.repository.PlaceClosureRepository;

/** 가려는 날에 닫는 곳. 날을 말하지 않았으면 한국 시간 오늘로 본다. */
@Component
public class VisitClosures {

    private static final Logger log = LoggerFactory.getLogger(VisitClosures.class);
    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

    private final PlaceClosureRepository closures;
    private final Clock clock;

    @Autowired
    public VisitClosures(PlaceClosureRepository closures) {
        this(closures, Clock.system(KOREA));
    }

    VisitClosures(
            PlaceClosureRepository closures,
            Clock clock
    ) {
        this.closures = closures;
        this.clock = clock;
    }

    /**
     * @param placeIds 전체가 닫혀 후보에서 뺄 장소
     * @param sentences 일부 시설이 멈춘 장소마다 근거로 쓰지 않을 문장을 찾는 규칙
     * @param notices 곧 전체가 닫힐 장소마다 카드에 보일 말
     */
    public record Closed(
            List<Long> placeIds,
            Map<Long, Pattern> sentences,
            Map<Long, String> notices
    ) {}

    public Closed execute(ConversationRequest request) {
        LocalDate today = LocalDate.now(clock);
        VisitPeriod visit = visit(request, today);
        List<PlaceClosure> known = closures.findAll();
        // 자료마다 한 줄이라, 하나라도 닫는다고 한 날은 닫힌 날이다. 며칠을 말했으면 그동안 계속 닫힌 것만 뺀다.
        List<PlaceClosure> closed = known.stream()
                .collect(Collectors.groupingBy(closure -> List.of(closure.placeId(), closure.scope(), closure.facility())))
                .values().stream()
                .filter(sources -> visit.days().allMatch(day -> sources.stream().anyMatch(source -> source.covers(day))))
                .flatMap(Collection::stream)
                .toList();
        List<Long> places = closed.stream().filter(closure -> closure.scope() == Scope.WHOLE).map(PlaceClosure::placeId).distinct().sorted().toList();
        log.info("방문일에 닫는 곳 제외: {}~{}, placeIds={}", visit.from(), visit.to(), places);
        return new Closed(places, closed.stream()
                .filter(closure -> closure.scope() == Scope.FACILITY && closure.sentencePattern() != null)
                .collect(Collectors.toMap(PlaceClosure::placeId, PlaceClosure::sentencePattern, VisitClosures::either)),
                notices(known, today));
    }

    /** 가려는 날에는 열어도 곧 닫으면 알린다. 후보에서 빼지는 않는다. */
    private static Map<Long, String> notices(
            List<PlaceClosure> known,
            LocalDate today
    ) {
        Map<Long, String> notices = new HashMap<>();
        known.stream().filter(closure -> closure.scope() == Scope.WHOLE).collect(Collectors.groupingBy(PlaceClosure::placeId))
                .forEach((placeId, sources) -> ClosingNotice.of(sources, today).ifPresent(text -> notices.put(placeId, text)));
        return Map.copyOf(notices);
    }

    static Pattern either(
            Pattern first,
            Pattern second
    ) {
        return Pattern.compile("(?:%s)|(?:%s)".formatted(first.pattern(), second.pattern()));
    }

    /** "더 조용한 데로"처럼 이어서 한 말에는 날이 없으므로 앞에서 말한 날 가운데 가장 나중 것을 쓴다. */
    private static VisitPeriod visit(
            ConversationRequest request,
            LocalDate today
    ) {
        List<HistoryMessage> history = request.history();
        Stream<String> earlier = IntStream.iterate(history.size() - 1, index -> index >= 0, index -> index - 1).mapToObj(history::get)
                .filter(said -> said.role() == HistoryRole.USER).map(HistoryMessage::content);
        return Stream.concat(Stream.of(request.message()), earlier)
                .flatMap(said -> VisitPeriod.of(said, today).stream())
                .findFirst().orElseGet(() -> VisitPeriod.on(today));
    }
}
