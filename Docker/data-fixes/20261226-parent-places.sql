-- 사용자가 확인한 상위 장소 연결(2026-12-26). 장소 DB와 검색 DB에 같은 값으로 적용한다. DB마다 번호가 다를 수 있어 contentid로 찾는다.
-- 실행: psql -v ON_ERROR_STOP=1 -v tbl=places -v key=id -f 이 파일        (장소 DB)
--       psql -v ON_ERROR_STOP=1 -v tbl=place_embeddings -v key=place_id -f 이 파일  (검색 DB, 새 장소가 색인된 뒤)
BEGIN;
CREATE TEMP TABLE link (child_id BIGINT, parent_id BIGINT) ON COMMIT DROP;
INSERT INTO link
SELECT child.:"key", parent.:"key"
FROM (VALUES ('경희궁 흥화문', '경희궁', '126484'), ('덕수궁 대한문', '덕수궁', '126509'), ('탑골공원 팔각정', '탑골공원', '129534'),
             ('창경궁 대온실', '창경궁', NULL), ('창경궁 명정전', '창경궁', NULL),
             ('건청궁', '경복궁', '126508'), ('광화문', '경복궁', '126508'),
             ('창덕궁 낙선재', '창덕궁과 후원 [유네스코 세계유산]', '127642'), ('창덕궁 인정문', '창덕궁과 후원 [유네스코 세계유산]', '127642'),
             ('창덕궁 다래나무', '창덕궁과 후원 [유네스코 세계유산]', '127642'), ('창덕궁 향나무', '창덕궁과 후원 [유네스코 세계유산]', '127642'),
             ('경희궁 숭정전', '경희궁', '126484'), ('덕수궁 돈덕전', '덕수궁', '126509')) AS pair(child_name, parent_name, parent_content_id)
JOIN :"tbl" child ON child.name = pair.child_name
JOIN :"tbl" parent ON parent.name = pair.parent_name AND parent.tour_content_id = coalesce(pair.parent_content_id, parent.tour_content_id);
INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT l.child_id, 'parent_place_id', p.parent_place_id::text, l.parent_id::text, '사용자 지정' FROM link l JOIN :"tbl" p ON p.:"key" = l.child_id
ON CONFLICT (place_id, field) DO NOTHING; -- 쌍을 추가해 다시 실행할 수 있게 한다
UPDATE :"tbl" p SET parent_place_id = l.parent_id FROM link l WHERE p.:"key" = l.child_id;
DO $$ BEGIN
    IF (SELECT count(*) FROM link) <> 13 THEN RAISE EXCEPTION '연결 대상 13쌍과 실제 데이터가 다릅니다'; END IF;
END $$;
COMMIT;
