package com.yollo.TravelMate.domain.place.location;

/** 사용자의 말에서 찾은 기준 위치의 종류. */
public enum LocationType {
    CURRENT_LOCATION, NAMED_PLACE, SELECTED_PLACE, ADMIN_AREA, NONE;

    /** 기준점에서 반경으로 찾는 종류인지. */
    public boolean hasRadius() {
        return this != ADMIN_AREA && this != NONE;
    }
}
