package com.yollo.TravelMate.domain.place.data.internal;

/** 장소 안에 어떤 종류의 곳이 있는지 자료를 읽어 정한 결과. */
public enum ContainmentStatus {
    /** 안에 있다고 말하는 문장이 있다. */
    FOUND,
    /** 자료에서 확인되지 않았다. 없다는 뜻이 아니다. */
    NOT_CONFIRMED,
    /** 없다고 말하는 문장이 있다. */
    STATED_ABSENT
}
