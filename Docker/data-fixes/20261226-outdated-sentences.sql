-- 지금은 맞지 않는 소개 문장(2026-12-26). 장소 DB 전용이며 contentid로 찾는다. 소개 원문은 그대로 두고 화면과 추천 근거에서만 뺀다.
-- 먼저 Docker/migrations/20261226c_place_corrections.sql을 적용한다.
-- 실행: psql -v ON_ERROR_STOP=1 -f 이 파일   (다시 실행해도 결과가 같다)
BEGIN;
CREATE TEMP TABLE outdated (tour_content_id TEXT, name TEXT, sentence TEXT, source TEXT) ON COMMIT DROP;
INSERT INTO outdated VALUES
    ('3425093', '서울 인디스페이스', '위치는 서울 종로구에 있으며, 누구나 편하게 찾아와 독립영화를 즐길 수 있는 문화 공간이다.',
     '공식 홈페이지 오시는 길(https://indiespace.kr/notice, 2026-12-26 확인): 서울 마포구 양화로 176 롯데시네마 홍대입구 8층');

-- 이름이나 문장이 지금 자료와 다르면 자료가 이미 바뀐 것이므로 넣지 않고 멈춘다.
DO $$
DECLARE
    broken TEXT;
BEGIN
    SELECT string_agg(o.name, ', ') INTO broken
    FROM outdated o LEFT JOIN places p ON p.tour_content_id = o.tour_content_id
    WHERE p.id IS NULL OR p.name <> o.name OR position(o.sentence IN p.description) = 0;
    IF broken IS NOT NULL THEN RAISE EXCEPTION '소개 문장을 확인할 수 없는 장소: %', broken; END IF;
END $$;

INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT p.id, 'outdated_sentence', o.sentence, NULL, o.source
FROM outdated o JOIN places p ON p.tour_content_id = o.tour_content_id
ON CONFLICT (place_id, field) DO UPDATE SET old_value = EXCLUDED.old_value, source = EXCLUDED.source;
COMMIT;
