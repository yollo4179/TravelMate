package com.yollo.TravelMate.domain.place.location;

import java.util.regex.Pattern;

import com.yollo.TravelMate.domain.place.location.LocationQuery.Location;
import com.yollo.TravelMate.domain.place.location.LocationQuery.Range;

/**
 * 위치 분석이 위치나 이동 범위로 잘못 읽는 말을 바로잡는다. 그대로 두면 앱이 필요 없는 위치를 묻거나 찾지 않고 멈춘다.
 * 사용자가 한 말에 근거가 있을 때만 고치고, 나머지는 분석한 그대로 둔다.
 */
final class LocationMisreads {

    /** 어디인지 정해지지 않는 말. "도심공항터미널"처럼 이름의 일부면 해당하지 않는다. */
    private static final Pattern GENERIC_ANCHOR = Pattern.compile("(?:도심|시내|도시|번화가|중심가|중심지|시가지)(?:지|권)?(?:\\s*(?:속|안|쪽|한복판))?");
    private static final Pattern CAR = Pattern.compile("(?<![가-힣])차(?:를|로|가|는|도|만)?(?=\\s|$|[.,!?])|자동차|자가용|승용차|차량|운전|주차");
    private static final String HOURS = "(?:\\d+|반|한|두|세|네|서너|두세|두어|너댓|네다섯|다섯|여섯|몇)\\s*시간(?:\\s*반)?|반나절|한나절";
    private static final String MINUTES = "(?:\\d+|[일이삼사오육칠팔구]?십[일이삼사오육칠팔구]?)\\s*분";
    private static final String TIME = "(?:" + HOURS + "|" + MINUTES + ")";
    private static final Pattern TRAVEL_AMOUNT = Pattern.compile(TIME + "|(?:\\d|[일이삼사오육칠팔구십백천])\\s*(?:km|m|킬로|미터|키로)", Pattern.CASE_INSENSITIVE);
    /** 머물거나 걷는 데 쓰는 시간. "걸어서 30분"과 "30분 걸을 수 있는 거리"는 가는 데 걸리는 시간이다. */
    private static final Pattern STAY = Pattern.compile(
            "(?<!(?:걸어서|도보로?|차로)\\s{0,2})(?<![\\d일이삼사오육칠팔구십])" + TIME
                    + "(?:\\s*(?:쯤|정도|가량|동안|내내|넘게|이상|은|는))*(?:\\s*(?:길게|오래|천천히|푹|계속|이어서))*"
                    + "\\s*(?:(?<=길게|오래)|머물|머무|있(?:을|어도|다가|기)|놀|보내|보낼|쉬|쉴|둘러|구경|산책|걷기\\s*좋|걷는\\s*(?:코스|길)|걸을\\s*(?:수\\s*있는|만한|곳|데|코스|길))"
                    + "(?![^.?!]{0,8}거리)");
    private static final Pattern SAYS_NEAR = Pattern.compile("근처|주변|인근|가까|멀지|코앞|걸어서|걸어갈|도보|여기|이\\s*동네|내\\s*위치|현재\\s*위치|(?:지금|내가)\\s*있는|(?:우리|내)\\s*(?:집|동네)|집에서");

    /** 지금 있는 곳을 가리키는 말. "이 공원"처럼 이름 없이 가리키는 말도 든다. */
    private static final Pattern SAYS_WHERE_I_AM = Pattern.compile(
            "근처|주변|인근|근방|부근|가까|가깝|멀지|멀리\\s*(?:안|가지)|코앞|바로\\s*앞|걸어갈|걸어\\s*가|여기|이쪽|(?<![가-힣])이\\s*(?:동네|근처|주변)|(?<![가-힣])이\\s+[가-힣]"
                    + "|(?:내|현재|지금)\\s*위치|현위치|(?:지금|내가)\\s*있는|(?:우리|내)\\s*(?:집|동네|숙소)|집에서|숙소에서");
    private static final String AMOUNT = "(?:" + TIME + "|" + "(?:\\d+(?:\\.\\d+)?|[일이삼사오육칠팔구십백천]+)\\s*(?:km|m|킬로|미터|키로)[가-힣]{0,2}" + ")";
    private static final String GO = "(?:갈|가는|가서|가면|도착|닿|이동)";
    private static final String BY = "(?:걸어서|걸어|도보로?|(?<![가-힣])차로|차\\s*타고|버스로?|지하철로?|전철로?|택시로?|자전거로?|대중교통으로?)";
    /** 거기서 가는 거리나 시간. "걸어서 둘러보기 좋은"이나 "한 시간 안에 둘러볼"은 그곳에서 하는 일이다. */
    private static final Pattern SAYS_GOING = Pattern.compile(
            "(?:" + BY + "|역에서)\\s*" + AMOUNT
                    + "|" + BY + "[^.?!]{0,6}" + GO
                    + "|" + AMOUNT + "\\s*(?:쯤|정도)?\\s*(?:거리(?!\\s*(?:추천|알려|구경))|(?:이내|안|내)(?:에서?|로|으로|의)?(?![^.?!]{0,12}(?:둘러|구경|돌아|볼|보고|끝)))"
                    + "|" + AMOUNT + "[^.?!]{0,12}(?:" + GO + "|거리(?:에|로|의|\\s*안|\\s*내))",
            Pattern.CASE_INSENSITIVE);

    private LocationMisreads() {}

    /** @param requiresSpoken 지금 위치라는 답을, 사용자가 지금 있는 곳이나 거기서 가는 거리와 시간을 말했을 때만 믿는다 */
    static LocationQuery corrected(
            String message,
            LocationQuery query,
            boolean requiresSpoken
    ) {
        boolean imagined = requiresSpoken && query.location().type() == LocationType.CURRENT_LOCATION && !saysCurrentLocation(message);
        return imagined ? nowhere(query) : withoutImaginedTravel(message, withoutGenericAnchor(query));
    }

    private static boolean saysCurrentLocation(String message) {
        return SAYS_WHERE_I_AM.matcher(message).find() || SAYS_GOING.matcher(message).find();
    }

    private static LocationQuery withoutGenericAnchor(LocationQuery query) {
        Location location = query.location();
        boolean generic = switch (location.type()) {
            case NAMED_PLACE -> isGeneric(location.name());
            case ADMIN_AREA -> isGeneric(location.city());
            default -> false;
        };
        return generic ? nowhere(query) : query;
    }

    private static boolean isGeneric(String spoken) {
        return GENERIC_ANCHOR.matcher(spoken.strip()).matches();
    }

    private static LocationQuery withoutImaginedTravel(
            String message,
            LocationQuery query
    ) {
        boolean saysStay = STAY.matcher(message).find();
        if (!saysStay && !CAR.matcher(message).find()) return query;
        if (TRAVEL_AMOUNT.matcher(STAY.matcher(message).replaceAll(" ")).find()) return query;
        if (query.location().type() == LocationType.CURRENT_LOCATION && !SAYS_NEAR.matcher(message).find()) return nowhere(query);
        return new LocationQuery(
                query.semanticQuery(),
                query.location(),
                new Range(null, null, null, query.range().phrase()),
                query.excludePlaceNames()
        );
    }

    private static LocationQuery nowhere(LocationQuery query) {
        return new LocationQuery(
                query.semanticQuery(),
                new Location(LocationType.NONE, null, null),
                new Range(null, null, null, null),
                query.excludePlaceNames()
        );
    }
}
