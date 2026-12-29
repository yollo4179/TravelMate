package com.yollo.TravelMate.domain.conversation.data;

/** 몸 상태를 말한 질문을 어떻게 다뤘는가. 무슨 몸 상태인지는 남기지 않는다. */
public enum BodyHandling {
    NONE,
    /** 다닐 수 있다고 적힌 곳에서만 찾았다. */
    NARROWED,
    /** 찾지 않고 확인할 누리집을 안내했다. */
    GUIDED,
    /** 안내를 본 사용자가 몸 상태를 빼고 찾기로 했다. */
    IGNORED
}
