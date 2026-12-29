-- TourAPI 서울 관광지 목록에 더는 나오지 않는 기존 장소의 지역 코드를 채운다(2026-12-26, 장소 DB 전용).
-- 새 코드로 수집을 한 번 돌린 뒤 실행한다: psql -v ON_ERROR_STOP=1 -f 이 파일
-- 29곳 중 19곳은 문화시설(14)로 분류가 바뀌었고 TourAPI 상세 조회의 코드가 저장된 구와 모두 같았다. 10곳은 삭제돼 저장된 구만 근거다.
BEGIN;
CREATE TEMP TABLE code_fix ON COMMIT DROP AS
SELECT p.id, min(n.code) AS code
FROM places p JOIN legal_district_names n ON n.region_name = p.region AND n.district_name = p.city
WHERE p.legal_district_code IS NULL
GROUP BY p.id
HAVING count(*) = 1;   -- 이름 하나가 여러 코드를 가리키면 추측하지 않고 비워 둔다.

INSERT INTO place_corrections (place_id, field, old_value, new_value, source)
SELECT id, 'legal_district_code', NULL, code, '저장된 시도·구 이름을 TourAPI 법정동 코드표에서 찾음' FROM code_fix;
UPDATE places p SET legal_district_code = f.code FROM code_fix f WHERE f.id = p.id;
COMMIT;
