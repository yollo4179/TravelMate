package com.yollo.TravelMate.domain.place.data.internal;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 공식 자료 한 곳이 알린 닫는 기간. 자료끼리 날짜가 다르면 자료마다 하나씩 있다.
 *
 * @param facility 닫는 시설. 장소 전체면 구분용 이름이다
 * @param sentencePattern 그 시설을 말하는 문장을 찾는 규칙, 없으면 null
 * @param startsOn 첫날. 언제부터인지 모르고 이미 닫혀 있으면 null
 * @param endsOn 마지막 날. 다시 여는 날이 정해지지 않았으면 null
 * @param repeatsYearly 해마다 되풀이되면 true. 이때 날짜의 연도는 뜻이 없다
 */
public record PlaceClosure(
        long placeId,
        Scope scope,
        String facility,
        Pattern sentencePattern,
        LocalDate startsOn,
        LocalDate endsOn,
        boolean repeatsYearly
) {
    public enum Scope { WHOLE, FACILITY }

    /** @param endsOn 다시 여는 날이 정해지지 않았으면 null */
    public record Period(
            LocalDate startsOn,
            LocalDate endsOn
    ) {}

    /** 그날 뒤에 시작하는 가장 가까운 휴관. 이미 시작했거나 언제부터인지 모르면 비어 있다. */
    public Optional<Period> nextAfter(LocalDate day) {
        if (startsOn == null) return Optional.empty();
        if (!repeatsYearly) return startsOn.isAfter(day) ? Optional.of(new Period(startsOn, endsOn)) : Optional.empty();
        LocalDate thisYear = MonthDay.from(startsOn).atYear(day.getYear());
        LocalDate first = thisYear.isAfter(day) ? thisYear : MonthDay.from(startsOn).atYear(day.getYear() + 1);
        LocalDate last = MonthDay.from(endsOn).atYear(first.getYear());
        return Optional.of(new Period(first, last.isBefore(first) ? MonthDay.from(endsOn).atYear(first.getYear() + 1) : last));
    }

    public boolean covers(LocalDate day) {
        if (!repeatsYearly) return (startsOn == null || !day.isBefore(startsOn)) && (endsOn == null || !day.isAfter(endsOn));
        MonthDay first = MonthDay.from(startsOn);
        MonthDay last = MonthDay.from(endsOn);
        MonthDay visit = MonthDay.from(day);
        boolean afterFirst = !visit.isBefore(first);
        boolean beforeLast = !visit.isAfter(last);
        // 11월 1일~3월 31일처럼 해를 넘기면 첫날 뒤이거나 마지막 날 앞이다.
        return first.isAfter(last) ? afterFirst || beforeLast : afterFirst && beforeLast;
    }
}
