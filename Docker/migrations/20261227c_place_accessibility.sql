-- 한국관광공사 무장애 여행 정보(KorWithService2)의 원문. 빈 항목은 "안 됨"이 아니라 "모름"이다.
CREATE TABLE IF NOT EXISTS tour_accessibility_raw (
    tour_content_id VARCHAR(50) PRIMARY KEY,
    raw_list        JSONB       NOT NULL,
    raw_detail      JSONB       NOT NULL,
    source_url      TEXT        NOT NULL,
    fetched_at      TIMESTAMPTZ NOT NULL
);
COMMENT ON COLUMN tour_accessibility_raw.source_url IS '받은 주소. 인증키는 뺐다';

-- 다닐 수 있다고 자료에 직접 적힌 장소. 몸 상태를 말한 질문은 여기에 있는 곳에서만 찾는다. 고른 규칙은 ACCESSIBLE_RULES.md에 있다.
CREATE TABLE IF NOT EXISTS place_walkable (
    place_id   BIGINT      PRIMARY KEY REFERENCES places(id) ON DELETE CASCADE,
    basis      VARCHAR(20) NOT NULL CHECK (basis IN ('OFFICIAL', 'DESCRIPTION', 'REVIEW')),
    fact       TEXT        NOT NULL,
    source_url TEXT,
    checked_on DATE        NOT NULL
);
COMMENT ON COLUMN place_walkable.basis IS 'OFFICIAL: 무장애 정보의 접근로나 출입통로, DESCRIPTION: 소개 글, REVIEW: 후기';
COMMENT ON COLUMN place_walkable.fact IS '자료에서 그대로 옮긴 말. 카드에 보인다';
COMMENT ON COLUMN place_walkable.source_url IS '소개 글이면 NULL';
