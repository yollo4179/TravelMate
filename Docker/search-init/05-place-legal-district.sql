-- 지역 검색용 법정동 코드(시도 + 시군구, 종로구 11110). 이미 데이터가 있는 DB에는 이 파일을 한 번 직접 실행한다.
-- 이름을 코드로 바꾸는 표는 장소 DB(legal_district_names)에만 두고, 검색 요청은 코드로 받는다.
ALTER TABLE place_embeddings ADD COLUMN IF NOT EXISTS legal_district_code VARCHAR(10);
CREATE INDEX IF NOT EXISTS idx_place_embeddings_legal_district_code ON place_embeddings (legal_district_code);
