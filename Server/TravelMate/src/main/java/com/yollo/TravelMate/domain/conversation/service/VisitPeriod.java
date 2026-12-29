package com.yollo.TravelMate.domain.conversation.service;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 가려는 날. 하루를 말했으면 첫날과 마지막 날이 같다. */
record VisitPeriod(
        LocalDate from,
        LocalDate to
) {
    /** "지난 주말에 갔던"처럼 이미 다녀온 때는 가려는 날이 아니다. */
    private static final Pattern PAST = Pattern.compile("(지난|저번|재작년|작년)\\s*\\S*");

    private static final List<String> SEASONS = List.of("봄", "여름", "가을", "겨울");

    static VisitPeriod on(LocalDate day) {
        return new VisitPeriod(day, day);
    }

    /** 말에 적힌 가려는 날. 없거나 이미 지난 날이면 비어 있다. */
    static Optional<VisitPeriod> of(
            String message,
            LocalDate today
    ) {
        String upcoming = PAST.matcher(message).replaceAll(" ");
        return Arrays.stream(Expression.values())
                .flatMap(expression -> expression.pattern.matcher(upcoming).results()
                        .flatMap(said -> expression.read(said, today).stream()))
                .filter(period -> !period.to.isBefore(today))
                .map(period -> period.from.isBefore(today) ? new VisitPeriod(today, period.to) : period)
                .findFirst();
    }

    Stream<LocalDate> days() {
        return from.datesUntil(to.plusDays(1));
    }

    /** 자세한 말부터 적는다. "오늘 말고 내일"은 내일이다. */
    private enum Expression {
        DATE("(?:(\\d{4})년\\s*|(내년)\\s*)?(\\d{1,2})월\\s*(\\d{1,2})일", (said, today) -> {
            int month = Integer.parseInt(said.group(3));
            int day = Integer.parseInt(said.group(4));
            LocalDate thisYear = LocalDate.of(year(said, today), month, day);
            return on(saysYear(said) || !thisYear.isBefore(today) ? thisYear : LocalDate.of(today.getYear() + 1, month, day));
        }),
        WEEKDAY("(?:(이번|다음|다다음)\\s*주\\s*)?([월화수목금토일])요일", (said, today) -> {
            DayOfWeek day = DayOfWeek.of("월화수목금토일".indexOf(said.group(2)) + 1);
            return on(said.group(1) == null
                    ? today.with(TemporalAdjusters.nextOrSame(day))
                    : monday(said.group(1), today).with(TemporalAdjusters.nextOrSame(day)));
        }),
        WEEKEND("(?:(이번|다음|다다음)\\s*)?(?:주\\s*)?주말", (said, today) -> {
            LocalDate monday = monday(said.group(1), today);
            return new VisitPeriod(monday.plusDays(5), monday.plusDays(6));
        }),
        DAY_AFTER_TOMORROW("모레", (said, today) -> on(today.plusDays(2))),
        TOMORROW("내일", (said, today) -> on(today.plusDays(1))),
        TODAY("오늘", (said, today) -> on(today)),
        WEEK("(이번|다음|다다음)\\s*주(?![가-힣]*말)", (said, today) -> {
            LocalDate monday = monday(said.group(1), today);
            return new VisitPeriod(monday, monday.plusDays(6));
        }),
        MONTH("(?:(\\d{4})년\\s*|(내년)\\s*)?(?<!\\d)(\\d{1,2})월", (said, today) -> {
            YearMonth thisYear = YearMonth.of(year(said, today), Integer.parseInt(said.group(3)));
            return months(saysYear(said) || !thisYear.isBefore(YearMonth.from(today)) ? thisYear : thisYear.plusYears(1), 1);
        }),
        RELATIVE_MONTH("(이번|다음|다다음)\\s*달", (said, today) -> months(YearMonth.from(today).plusMonths(steps(said.group(1))), 1)),
        SEASON("(?:(내년)\\s*)?(봄|여름|가을|겨울)(?:철|날)?(?:에|엔|방학)", (said, today) -> {
            // 겨울은 12월에 시작해 다음 해 2월에 끝나므로 1~2월에는 지난해에 시작한 겨울이다.
            YearMonth first = YearMonth.of(today.getYear() - 1, 3 + 3 * SEASONS.indexOf(said.group(2)));
            YearMonth next = Stream.iterate(first, start -> start.plusYears(1))
                    .filter(start -> !start.plusMonths(2).isBefore(YearMonth.from(today))).findFirst().orElseThrow();
            return months(said.group(1) != null && next.getYear() == today.getYear() ? next.plusYears(1) : next, 3);
        });

        private final Pattern pattern;
        private final BiFunction<MatchResult, LocalDate, VisitPeriod> reading;

        Expression(
                String pattern,
                BiFunction<MatchResult, LocalDate, VisitPeriod> reading
        ) {
            this.pattern = Pattern.compile(pattern);
            this.reading = reading;
        }

        /** "2월 30일"처럼 없는 날은 읽지 않는다. */
        private Optional<VisitPeriod> read(
                MatchResult said,
                LocalDate today
        ) {
            try {
                return Optional.of(reading.apply(said, today));
            } catch (DateTimeException noSuchDay) {
                return Optional.empty();
            }
        }

        private static boolean saysYear(MatchResult said) {
            return said.group(1) != null || said.group(2) != null;
        }

        private static int year(
                MatchResult said,
                LocalDate today
        ) {
            if (said.group(1) != null) return Integer.parseInt(said.group(1));
            return today.getYear() + (said.group(2) == null ? 0 : 1);
        }

        private static LocalDate monday(
                String said,
                LocalDate today
        ) {
            return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(steps(said));
        }

        private static int steps(String said) {
            return said == null || said.equals("이번") ? 0 : said.equals("다음") ? 1 : 2;
        }

        private static VisitPeriod months(
                YearMonth first,
                int count
        ) {
            return new VisitPeriod(first.atDay(1), first.plusMonths(count - 1).atEndOfMonth());
        }
    }
}
