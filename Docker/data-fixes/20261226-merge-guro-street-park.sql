-- 구로거리공원을 거리공원에 합친다(2026-12-26, 사용자 확인). 장소 DB와 검색 DB에 같은 값으로 적용하고, contentid로 찾는다.
-- 근거: TourAPI 주소가 둘 다 구로동 73-1이고, 서울시 글(mediahub 2007122)이 공원로 73-1의 공원을 구로 거리공원이라고 부른다.
-- 실행: psql -v ON_ERROR_STOP=1 -v tbl=places -v key=id -v state=status -v off=INACTIVE -f 이 파일        (장소 DB)
--       psql -v ON_ERROR_STOP=1 -v tbl=place_embeddings -v key=place_id -v state=document_status -v off=DELETED -f 이 파일  (검색 DB)
BEGIN;
CREATE TEMP TABLE merged ON COMMIT DROP AS
SELECT old.:"key" AS old_id, kept.:"key" AS kept_id, old.:"state" AS old_state
FROM :"tbl" old, :"tbl" kept
WHERE old.name = '구로거리공원' AND old.tour_content_id = '3447964'
  AND kept.name = '거리공원' AND kept.tour_content_id = '2733966'
  AND old.:"state" <> :'off';
DO $$ BEGIN
    IF (SELECT count(*) FROM merged) <> 1 THEN RAISE EXCEPTION '합칠 장소 한 쌍을 찾지 못했습니다'; END IF;
END $$;
INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT old_id, :'state', old_state, :'off', '거리공원(' || kept_id || ')과 같은 곳: 구로동 73-1' FROM merged;
UPDATE :"tbl" p SET :"state" = :'off' FROM merged WHERE p.:"key" = old_id;
SELECT to_regclass('place_alias') IS NOT NULL AS is_place_db \gset
\if :is_place_db
INSERT INTO place_alias (place_id, alias, normalized_alias, type, source)
SELECT kept_id, '구로거리공원', '구로거리공원', 'ALT_NAME', '합치기 전 이름' FROM merged;
INSERT INTO place_merged_contents (tour_content_id, place_id, source) SELECT '3447964', kept_id, '구로거리공원' FROM merged;
\endif
COMMIT;
