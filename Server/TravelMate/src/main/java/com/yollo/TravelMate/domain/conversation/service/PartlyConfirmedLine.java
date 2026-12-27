package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 확인한 것과 확인하지 못한 것을 나눠 말한다. "공원은 맞는데, 조용한지는 후기에서 확인하지 못했어." */
final class PartlyConfirmedLine {
    private static final Pattern BEFORE_PLACE = Pattern.compile("(.*[가-힣]) (?:곳|데|장소)");
    private static final Pattern MODIFIER = Pattern.compile(".*[가-힣][은는한]");
    private static final Pattern NOUN_FORM = Pattern.compile("(.*[가-힣])(음|함)");
    private static final Pattern ADJECTIVE_STEM = Pattern.compile(".*[많적좋넓높낮깊맑밝]");
    private static final char FIRST_SYLLABLE = '가';
    private static final int FINALS = 28;
    private static final int FINAL_N = 4;

    private PartlyConfirmedLine() {}

    /** @param typeName 표로 확인한 장소 종류, 말하지 않았으면 null */
    static String of(
            String typeName,
            List<String> confirmed,
            List<String> unknown
    ) {
        String said = confirmed.isEmpty() ? "" : joined(confirmed, " 것").replaceFirst("것$", "건 확인했는데, ");
        String type = typeName == null ? "" : typeName + (hasFinal(typeName) ? "은 " : "는 ") + (confirmed.isEmpty() ? "맞는데, " : "맞고, ");
        String missing = unknown.isEmpty() ? "후기에서는 " : joined(unknown, "지") + "는 후기에서 ";
        return type + said + missing + "확인하지 못했어.";
    }

    private static String joined(
            List<String> conditions,
            String ending
    ) {
        Function<String, String> form = condition -> modifier(condition).orElse("‘" + condition + "’에 맞는") + ending;
        return conditions.stream().map(form).collect(Collectors.joining(", "));
    }

    /** "조용한 곳", "조용함" → "조용한". 바꾸는 법을 모르는 말은 빈 값이라 따옴표로 옮긴다. */
    private static Optional<String> modifier(String condition) {
        Matcher place = BEFORE_PLACE.matcher(condition);
        if (place.matches()) return finalOf(place.group(1)) == FINAL_N ? Optional.of(place.group(1)) : Optional.empty();
        if (MODIFIER.matcher(condition).matches()) return Optional.of(condition);
        Matcher noun = NOUN_FORM.matcher(condition);
        if (!noun.matches() || condition.endsWith("포함")) return Optional.empty();
        String stem = noun.group(1);
        if (noun.group(2).equals("함")) return Optional.of(stem + "한");
        if (stem.endsWith("있") || stem.endsWith("없")) return Optional.of(stem + "는");
        return ADJECTIVE_STEM.matcher(stem).matches() ? Optional.of(stem + "은") : Optional.empty();
    }

    private static boolean hasFinal(String word) {
        return finalOf(word) != 0;
    }

    private static int finalOf(String word) {
        return (word.charAt(word.length() - 1) - FIRST_SYLLABLE) % FINALS;
    }
}
