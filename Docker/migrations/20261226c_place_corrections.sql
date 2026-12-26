-- 공식 자료로 바로잡은 장소 정보. 추천 카드가 읽으므로 새 서버보다 먼저 만든다. 데이터 수정 스크립트가 이미 만들었으면 그대로 둔다.
CREATE TABLE IF NOT EXISTS place_corrections (
    place_id BIGINT NOT NULL,
    field TEXT NOT NULL,
    old_value TEXT,
    new_value TEXT,
    source TEXT NOT NULL,
    corrected_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (place_id, field)
);
