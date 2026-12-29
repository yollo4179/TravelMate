-- 장소 데이터 수정(2026-12-26). 장소 원본 DB와 검색 DB에 같은 값으로 적용한다.
-- 실행: psql -v ON_ERROR_STOP=1 -v tbl=places -v key=id -f 이 파일        (장소 DB)
--       psql -v ON_ERROR_STOP=1 -v tbl=place_embeddings -v key=place_id -f 이 파일  (검색 DB)
BEGIN;
ALTER TABLE :"tbl" ADD COLUMN IF NOT EXISTS parent_place_id BIGINT REFERENCES :"tbl"(:"key");
CREATE TABLE IF NOT EXISTS place_corrections (
    place_id BIGINT NOT NULL,
    field TEXT NOT NULL,
    old_value TEXT,
    new_value TEXT,
    source TEXT NOT NULL,
    corrected_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (place_id, field)
);

CREATE TEMP TABLE fix (place_id BIGINT, name TEXT, latitude FLOAT8, longitude FLOAT8, source TEXT) ON COMMIT DROP;
INSERT INTO fix VALUES
    (18,  '계남근린공원',         37.5093678747, 126.8558425206, 'TourAPI detailCommon2 2611568 재조회'),
    (19,  '계남근린공원',         37.5098751207, 126.8550905317, 'TourAPI detailCommon2 3428372 재조회'),
    (268, '아차산배수지체육공원', 37.5488,       127.0967,       'TourAPI detailCommon2 재조회, 카카오 장소와 10m 이내'),
    (375, '증산체육공원',         37.5842,       126.9028,       'TourAPI detailCommon2 재조회, 카카오 장소와 10m 이내'),
    (432, '호국지장사(서울)',     37.4988836325, 126.9648975047, 'TourAPI detailCommon2 재조회, 카카오 장소와 일치'),
    (140, '방배배수지체육공원',   37.4724746409, 126.9923579459, '카카오 장소: TourAPI 도로명 주소(남부순환로296길 4-9)와 이름이 모두 일치'),
    (86,  '대치유수지체육공원',   NULL,          NULL,           '비움: TourAPI 좌표가 여전히 틀리고 주소(역삼로107길 20-30)가 변환되지 않음'),
    (235, '성촌공원',             NULL,          NULL,           '비움: TourAPI 주소(이촌로 124)와 카카오 장소(원효로4가)가 1.1km 어긋남');

INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT f.place_id, 'coordinates', p.latitude || ',' || p.longitude, f.latitude || ',' || f.longitude, f.source
FROM fix f JOIN :"tbl" p ON p.:"key" = f.place_id AND p.name = f.name AND p.latitude NOT BETWEEN 33 AND 39
UNION ALL
SELECT p.:"key", 'city', p.city, '종로', '저장된 좌표의 카카오 주소: 서울 종로구 익선동 166-17 (TourAPI에서는 삭제된 장소)'
FROM :"tbl" p WHERE p.:"key" = 355 AND p.name = '익선동 한옥거리' AND p.city IS NULL
UNION ALL
SELECT p.:"key", 'parent_place_id', p.parent_place_id::text, '378', '사용자 지정: 창경궁 홍화문은 창경궁의 정문'
FROM :"tbl" p WHERE p.:"key" = 379 AND p.name = '창경궁 홍화문' AND p.parent_place_id IS NULL;

UPDATE :"tbl" p SET latitude = f.latitude, longitude = f.longitude
FROM fix f JOIN place_corrections c ON c.place_id = f.place_id AND c.field = 'coordinates' WHERE p.:"key" = f.place_id;
UPDATE :"tbl" p SET city = c.new_value FROM place_corrections c WHERE c.place_id = p.:"key" AND c.field = 'city';
UPDATE :"tbl" p SET parent_place_id = c.new_value::bigint FROM place_corrections c WHERE c.place_id = p.:"key" AND c.field = 'parent_place_id';

-- 이름이나 ID가 예상과 다르면 일부만 고쳐진 채 끝나지 않도록 되돌린다.
DO $$ BEGIN
    IF (SELECT count(*) FROM place_corrections) <> 10 THEN RAISE EXCEPTION '수정 대상 10건과 실제 데이터가 다릅니다'; END IF;
END $$;
COMMIT;
