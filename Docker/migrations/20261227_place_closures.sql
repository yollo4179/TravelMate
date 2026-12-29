-- 공식 자료에 적힌 닫는 기간. 같은 시설이라도 자료마다 한 줄씩 넣어, 하나라도 닫는다고 한 날은 닫힌 날로 본다.
-- repeats_yearly면 월과 일만 쓴다. 2월 말까지면 윤년의 2월 29일을 넣는다.
CREATE TABLE IF NOT EXISTS place_closures (
    place_id         BIGINT      NOT NULL REFERENCES places(id) ON DELETE CASCADE,
    scope            VARCHAR(10) NOT NULL CHECK (scope IN ('WHOLE', 'FACILITY')),
    facility         TEXT        NOT NULL,
    sentence_pattern TEXT,
    starts_on        DATE,
    ends_on          DATE,
    repeats_yearly   BOOLEAN     NOT NULL,
    source_url       TEXT        NOT NULL,
    checked_on       DATE        NOT NULL,
    PRIMARY KEY (place_id, facility, source_url),
    CHECK (scope = 'FACILITY' OR sentence_pattern IS NULL),
    CHECK (NOT repeats_yearly OR (starts_on IS NOT NULL AND ends_on IS NOT NULL)),
    CHECK (repeats_yearly OR starts_on <= ends_on)
);
COMMENT ON COLUMN place_closures.sentence_pattern IS '일부 시설만 닫을 때 그 시설을 말하는 문장을 찾는 정규식. 문장으로 가려낼 수 없으면 NULL';
COMMENT ON COLUMN place_closures.starts_on IS '첫날. 언제부터인지 모르고 이미 닫혀 있으면 NULL';
COMMENT ON COLUMN place_closures.ends_on IS '마지막 날. 다시 여는 날이 정해지지 않았으면 NULL';
