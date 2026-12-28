-- 장소 안에 다른 종류의 곳(분수, 산책길 등)이 있는지 자료를 미리 읽어 정한 결과. 다시 계산할 곳은 data-fixes/load_containment.py가 찾는다.
CREATE TABLE IF NOT EXISTS place_containment (
    place_id           BIGINT      NOT NULL REFERENCES places(id) ON DELETE CASCADE,
    place_type         VARCHAR(40) NOT NULL,
    status             VARCHAR(20) NOT NULL CHECK (status IN ('FOUND', 'NOT_CONFIRMED', 'STATED_ABSENT')),
    evidence_text      TEXT,
    chunk_id           UUID,
    content_hash       CHAR(64)    NOT NULL,
    type_table_version CHAR(12)    NOT NULL,
    checked_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (place_id, place_type),
    CHECK ((status = 'NOT_CONFIRMED') = (evidence_text IS NULL) AND (evidence_text IS NULL) = (chunk_id IS NULL))
);
COMMENT ON COLUMN place_containment.place_type IS 'place-types-v2.json에서 INSIDE_OK인 종류. 장소 자체가 그 종류이면 줄이 없다';
COMMENT ON COLUMN place_containment.status IS 'NOT_CONFIRMED: 자료에서 확인되지 않음. 없다는 뜻이 아니다';
COMMENT ON COLUMN place_containment.content_hash IS '근거 문장이 아니라 그 장소의 활성 글 전부의 SHA-256. 글이 늘거나 바뀌면 다시 계산한다';
COMMENT ON COLUMN place_containment.type_table_version IS '그 종류의 정의로 만든 값. 정의가 바뀐 종류만 다시 계산한다';
