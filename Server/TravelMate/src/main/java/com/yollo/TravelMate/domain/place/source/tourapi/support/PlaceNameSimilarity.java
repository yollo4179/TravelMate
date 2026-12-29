package com.yollo.TravelMate.domain.place.source.tourapi.support;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 같은 장소가 다른 표기로 다시 등록됐는지 의심할 때 쓰는 이름 비교. 괄호, 띄어쓰기, 대소문자는 무시한다. */
public final class PlaceNameSimilarity {

    // 홍제폭포-홍제천인공폭포(0.73)는 걸리고, 봉국사-경국사(0.67)처럼 한 글자만 다른 짧은 이름은 걸리지 않는 값이다.
    private static final double MIN_SIMILARITY = 0.7;

    private PlaceNameSimilarity() {}

    public static boolean isSame(
            String name,
            String other
    ) {
        return !joined(name).isEmpty() && joined(name).equals(joined(other));
    }

    public static boolean isSimilar(
            String name,
            String other
    ) {
        return isSame(name, other)
                || containsAsWords(name, other)
                || containsAsWords(other, name)
                || similarity(joined(name), joined(other)) >= MIN_SIMILARITY;
    }

    /** '종로 무계원'의 '무계원', '덕수궁 대한문'의 '덕수궁'처럼 앞이나 뒤의 낱말이 통째로 같은지 본다. */
    private static boolean containsAsWords(
            String longer,
            String shorter
    ) {
        List<String> longerWords = words(longer);
        List<String> shorterWords = words(shorter);
        if (shorterWords.isEmpty() || shorterWords.size() >= longerWords.size()) {
            return false;
        }
        return longerWords.subList(0, shorterWords.size()).equals(shorterWords)
                || longerWords.subList(longerWords.size() - shorterWords.size(), longerWords.size()).equals(shorterWords);
    }

    private static List<String> words(String name) {
        String withoutBrackets = Normalizer.normalize(name, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ");
        return Arrays.stream(withoutBrackets.split("[^\\p{L}\\p{N}]+")).filter(word -> !word.isEmpty()).toList();
    }

    private static String joined(String name) {
        return String.join("", words(name));
    }

    /** 순서를 지키며 겹치는 글자의 비율(2 × 최장 공통 부분 수열 ÷ 두 길이의 합). */
    private static double similarity(
            String name,
            String other
    ) {
        if (name.isEmpty() || other.isEmpty()) {
            return 0;
        }
        int[] previous = new int[other.length() + 1];
        for (int row = 1; row <= name.length(); row++) {
            int[] current = new int[other.length() + 1];
            for (int column = 1; column <= other.length(); column++) {
                current[column] = name.charAt(row - 1) == other.charAt(column - 1)
                        ? previous[column - 1] + 1
                        : Math.max(previous[column], current[column - 1]);
            }
            previous = current;
        }
        return 2.0 * previous[other.length()] / (name.length() + other.length());
    }
}
