package com.yollo.TravelMate.domain.conversation.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure;
import com.yollo.TravelMate.domain.place.data.internal.PlaceClosure.Period;

/** 곧 닫는 곳의 추천 카드에 보일 말. 날짜를 틀리지 않게 LLM이 아니라 코드가 만든다. */
final class ClosingNotice {

    private static final int DAYS_AHEAD = 60;

    private ClosingNotice() {}

    /** @param sources 한 장소의 전체 휴관 자료. 자료끼리 날짜가 다르면 하나라도 닫는다고 한 날은 닫힌 날이다 */
    static Optional<String> of(
            List<PlaceClosure> sources,
            LocalDate today
    ) {
        List<Period> upcoming = sources.stream()
                .flatMap(source -> source.nextAfter(today).stream())
                .filter(period -> ChronoUnit.DAYS.between(today, period.startsOn()) <= DAYS_AHEAD)
                .sorted(Comparator.comparing(Period::startsOn))
                .toList();
        return upcoming.stream().reduce(ClosingNotice::joined).map(ClosingNotice::text);
    }

    /** 이어지거나 겹치면 한 기간으로 묶고, 떨어져 있으면 먼저 오는 것만 알린다. */
    private static Period joined(
            Period first,
            Period next
    ) {
        if (first.endsOn() == null || next.startsOn().isAfter(first.endsOn().plusDays(1))) return first;
        boolean longer = next.endsOn() == null || next.endsOn().isAfter(first.endsOn());
        return longer ? new Period(first.startsOn(), next.endsOn()) : first;
    }

    static String text(Period period) {
        LocalDate first = period.startsOn();
        LocalDate last = period.endsOn();
        String year = first.getYear() + "년 ";
        if (last == null) return year + day(first) + "부터 운영하지 않아요.";
        String lastYear = first.getYear() == last.getYear() ? "" : last.getYear() + "년 ";
        boolean wholeMonths = first.getDayOfMonth() == 1 && last.equals(YearMonth.from(last).atEndOfMonth());
        if (!wholeMonths) return year + day(first) + (first.equals(last) ? "" : "~" + lastYear + day(last)) + "은 운영하지 않아요.";
        if (YearMonth.from(first).equals(YearMonth.from(last))) return year + first.getMonthValue() + "월은 운영하지 않아요.";
        String firstMonth = first.getMonthValue() + (lastYear.isEmpty() ? "" : "월");
        return year + firstMonth + "~" + lastYear + last.getMonthValue() + "월은 운영하지 않아요.";
    }

    private static String day(LocalDate date) {
        return date.getMonthValue() + "월 " + date.getDayOfMonth() + "일";
    }
}
