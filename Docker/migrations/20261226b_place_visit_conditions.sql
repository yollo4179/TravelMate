-- 방문 조건. 공식 자료(운영자 홈페이지, 공공기관)에 적힌 것만 넣고 근거 문장과 출처를 함께 저장한다.
CREATE TABLE IF NOT EXISTS place_visit_conditions (
    place_id    BIGINT      NOT NULL REFERENCES places(id) ON DELETE CASCADE,
    type        VARCHAR(30) NOT NULL CHECK (type IN ('RESERVATION_REQUIRED', 'MEMBERS_ONLY')),
    quote       TEXT        NOT NULL,
    source      TEXT        NOT NULL,
    source_url  TEXT,
    checked_on  DATE        NOT NULL,
    PRIMARY KEY (place_id, type)
);
