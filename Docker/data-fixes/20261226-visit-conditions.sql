-- 예약해야 들어갈 수 있는 장소(2026-12-26). 장소 DB 전용이며 contentid로 찾는다.
-- 장소 전체가 예약제라고 공식 자료에 적힌 곳만 넣는다. 일부 시설, 프로그램, 요일에만 예약이 필요한 곳은 넣지 않는다.
-- 먼저 Docker/migrations/20261226b_place_visit_conditions.sql을 적용한다.
-- 실행: psql -v ON_ERROR_STOP=1 -f 이 파일   (다시 실행해도 결과가 같다)
BEGIN;
CREATE TEMP TABLE confirmed (tour_content_id TEXT, name TEXT, quote TEXT, source TEXT, source_url TEXT) ON COMMIT DROP;
INSERT INTO confirmed VALUES
    ('2767753', '후암거실', '3층 : 후암거실 (예약제 이용 가능)', '운영자 홈페이지(도시공감협동조합건축사사무소)', 'https://www.project-huam.com/huam_union'),
    ('2932122', '후암별채', '예약제로 운영되는 공간이며 1인 전용 공간이다.', '한국관광공사 TourAPI', NULL),
    ('130938', '광나루안전체험관', '체험하기 위해서는 온라인 사전 예약은 필수이며', '한국관광공사 TourAPI', NULL),
    ('2946527', '리얼 이스케이프 챌린지', '100% 예약제로 운영되기 때문에 네이버 예약 또는 홈페이지로 예약 후 방문을 해야 한다.', '한국관광공사 TourAPI', NULL),
    ('2452842', '아리수나라', '3세~9세 어린이를 대상으로 무료 예약제로 운영되고 있으며', '한국관광공사 TourAPI', NULL),
    ('3433029', '어깨동무스토리움', '예약이 필수이며, 주차와 입장도 무료로 운영된다.', '한국관광공사 TourAPI', NULL),
    ('2993194', '위라이드 서울전차', '네이버 예약을 통해 날짜와 좌석을 지정해 예매해야 이용이 가능하다.', '한국관광공사 TourAPI', NULL),
    ('753850', '키즈오토파크', '키즈오토파크를 방문하기 전 홈페이지에서 사전 예약은 필수이다.', '한국관광공사 TourAPI', NULL),
    ('3081993', '플레이스콤마', '이 공간은 100% 예약제로 운영되며', '한국관광공사 TourAPI', NULL),
    ('127375', '길동생태공원', '홈페이지에서 사전 예약 후 입장 가능', '한국관광공사 TourAPI', NULL);

-- 이름이 바뀌었거나 TourAPI 문장이 지금 자료에 없으면 근거가 사라진 것이므로 넣지 않고 멈춘다.
DO $$
DECLARE
    broken TEXT;
BEGIN
    SELECT string_agg(c.name, ', ') INTO broken
    FROM confirmed c LEFT JOIN places p ON p.tour_content_id = c.tour_content_id
    WHERE p.id IS NULL OR p.name <> c.name OR (c.source_url IS NULL AND position(c.quote IN p.description) = 0);
    IF broken IS NOT NULL THEN RAISE EXCEPTION '근거를 확인할 수 없는 장소: %', broken; END IF;
END $$;

INSERT INTO place_visit_conditions (place_id, type, quote, source, source_url, checked_on)
SELECT p.id, 'RESERVATION_REQUIRED', c.quote, c.source, c.source_url, DATE '2026-12-26'
FROM confirmed c JOIN places p ON p.tour_content_id = c.tour_content_id
ON CONFLICT (place_id, type) DO UPDATE SET
    quote = EXCLUDED.quote, source = EXCLUDED.source, source_url = EXCLUDED.source_url, checked_on = EXCLUDED.checked_on;
COMMIT;
