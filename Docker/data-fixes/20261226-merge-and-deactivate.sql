-- 중복 장소 합치기와 삭제된 장소 비활성(2026-12-26, 사용자 확인). 장소 DB 전용이며 검색 DB에는 변경 이벤트로 전달된다.
-- 실행: psql -v ON_ERROR_STOP=1 -f 이 파일   (마이그레이션 20261226_place_districts_and_status.sql을 적용한 뒤)
BEGIN;
CREATE TEMP TABLE fix (place_id BIGINT, name TEXT, field TEXT, new_value TEXT, source TEXT) ON COMMIT DROP;
INSERT INTO fix VALUES
    -- 기존 contentid가 TourAPI에서 삭제되고 같은 장소가 새 contentid로 등록됐다.
    (148, '법룡사',                'tour_content_id', '4127711', 'TourAPI 재등록: 이름이 같고 6m 거리'),
    (355, '익선동 한옥거리',       'tour_content_id', '2650046', 'TourAPI 재등록: 이름이 같고 47m 거리'),
    -- 같은 장소가 두 번 등록됐다. 기존 주소는 옆 건물을 가리키고 새 주소에는 카카오에도 같은 장소가 있다.
    (320, '용산공원 부분개방부지', 'coordinates', '37.5230097734,126.9891846341', 'TourAPI 2783317: 서빙고로 221(미군 장교숙소5단지). 기존 서빙고로 238은 서빙고역'),
    (371, '종로 무계원',           'coordinates', '37.591792406396586,126.96361099485867', 'TourAPI 3013272: 창의문로5가길 2(카카오 무계원). 기존 창의문로11길 4-1에는 무계원이 없음'),
    (371, '종로 무계원',           'name', '무계원', 'TourAPI 3013272, 카카오와 같은 이름'),
    (435, '홍제천인공폭포',        'coordinates', '37.580697,126.937621', 'TourAPI 2783698: 연희동 170-181(카카오 서대문 홍제폭포). 기존 연희로 248은 서대문구청'),
    (435, '홍제천인공폭포',        'name', '홍제폭포', 'TourAPI 2783698, 카카오와 같은 이름');
INSERT INTO fix SELECT id, name, 'status', 'INACTIVE', 'TourAPI에서 삭제됨(detailCommon2 결과 없음)'
FROM (VALUES (78, '다이나믹 메이즈 인사동'), (134, '문화철도959'), (179, '삼해소주'), (297, '연세굿데이치과의원 양재점'),
             (377, '차민성형외과의원'), (394, '청담도로공원'), (413, '풍납백제문화공원'), (448, 'G밸리 4차산업체험관')) AS deleted(id, name);

INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT f.place_id, f.field,
       CASE f.field WHEN 'tour_content_id' THEN p.tour_content_id WHEN 'name' THEN p.name WHEN 'status' THEN p.status
                    ELSE p.latitude || ',' || p.longitude END,
       f.new_value, f.source
FROM fix f JOIN places p ON p.id = f.place_id AND p.name = f.name;

INSERT INTO place_alias (place_id, alias, normalized_alias, type, source)
SELECT place_id, name, lower(regexp_replace(normalize(name, NFKC), '\s', '', 'g')), 'ALT_NAME', '합치기 전 이름'
FROM fix WHERE field = 'name';
INSERT INTO place_merged_contents (tour_content_id, place_id, source) VALUES
    ('2783317', 320, '용산공원 부분개방부지'), ('3013272', 371, '무계원'), ('2783698', 435, '홍제폭포');

UPDATE places p SET
    tour_content_id = coalesce(c.values->>'tour_content_id', p.tour_content_id),
    name            = coalesce(c.values->>'name', p.name),
    latitude        = coalesce(split_part(c.values->>'coordinates', ',', 1)::float8, p.latitude),
    longitude       = coalesce(split_part(c.values->>'coordinates', ',', 2)::float8, p.longitude),
    status          = coalesce(c.values->>'status', p.status)
FROM (SELECT place_id, jsonb_object_agg(field, new_value) AS values FROM fix GROUP BY place_id) c WHERE c.place_id = p.id;
UPDATE tour_api_raw SET processed_at = now() WHERE tour_content_id IN ('4127711', '2650046', '2783317', '3013272', '2783698');

-- 이름이나 ID가 예상과 다르면 일부만 고쳐진 채 끝나지 않도록 되돌린다.
DO $$ BEGIN
    IF (SELECT count(*) FROM fix f JOIN place_corrections c USING (place_id, field) WHERE c.new_value = f.new_value) <> 15 THEN
        RAISE EXCEPTION '수정 대상 15건과 실제 데이터가 다릅니다';
    END IF;
END $$;
COMMIT;
