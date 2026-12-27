package com.yollo.TravelMate.domain.conversation.data;

/** 보통 방문자보다 걷기, 서 있기, 계단, 이동이 힘든 사람이 함께 가는가. */
public enum MobilityNeed {
    NONE,
    /** 휠체어나 유모차만 말했다. 자료에 직접 적혀 있어 지금처럼 추천한다. */
    WHEELCHAIR_OR_STROLLER,
    /** 그 밖의 몸 상태. 맞는 곳인지 자료로 확인할 수 없어 추천하지 않고 안내한다. */
    OTHER
}
