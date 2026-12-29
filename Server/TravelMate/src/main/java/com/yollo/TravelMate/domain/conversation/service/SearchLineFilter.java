package com.yollo.TravelMate.domain.conversation.service;

import java.util.function.Consumer;
import java.util.regex.Pattern;

import com.yollo.TravelMate.domain.conversation.data.LiliBranch;

/**
 * LiLi는 위치를 확인하기 전에 "서울역 쪽이면 괜찮지"처럼 말한다. 장소를 찾는 갈래면 그 대사를 화면에 보내지 않는다.
 * 갈래는 JSON의 앞쪽에 오므로 알 수 있을 때까지만 모아 둔다.
 */
final class SearchLineFilter implements Consumer<String> {

    private static final Pattern BRANCH = Pattern.compile("\"branch\"\\s*:\\s*\"(\\w+)\"");

    private final Consumer<String> screen;
    private final StringBuilder held = new StringBuilder();
    private Boolean searching;

    SearchLineFilter(Consumer<String> screen) {
        this.screen = screen;
    }

    @Override
    public void accept(String piece) {
        if (searching != null) {
            if (!searching) screen.accept(piece);
            return;
        }
        held.append(piece);
        var branch = BRANCH.matcher(held);
        if (!branch.find()) return;
        searching = LiliBranch.SEARCH_PLACES.name().equals(branch.group(1));
        if (!searching) screen.accept(held.toString());
    }
}
