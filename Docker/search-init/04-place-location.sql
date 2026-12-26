-- 반경 검색용 위치. 이미 데이터가 있는 DB에는 이 파일을 한 번 직접 실행한다(여러 번 실행해도 안전하다).
CREATE EXTENSION IF NOT EXISTS postgis;

-- 위도·경도에서 자동 계산하므로 장소를 저장하는 코드는 바꾸지 않아도 되고, 두 값이 어긋날 수 없다.
-- 범위를 벗어난 좌표는 PostGIS가 다른 곳으로 옮겨 버리므로 비워 둔다.
ALTER TABLE place_embeddings ADD COLUMN IF NOT EXISTS location geography(Point, 4326)
    GENERATED ALWAYS AS (
        CASE WHEN latitude BETWEEN -90 AND 90 AND longitude BETWEEN -180 AND 180
             THEN ST_SetSRID(ST_MakePoint(longitude, latitude), 4326)::geography END
    ) STORED;

CREATE INDEX IF NOT EXISTS idx_place_embeddings_location ON place_embeddings USING gist (location);

-- 상위 장소(창경궁 ← 창경궁 홍화문). 상위가 기준점이거나 제외 대상이면 하위도 추천에서 뺀다.
-- 좌표가 같다는 이유로 채우지 않는다. 한 건물에 서로 다른 장소가 있을 수 있다.
ALTER TABLE place_embeddings ADD COLUMN IF NOT EXISTS parent_place_id BIGINT REFERENCES place_embeddings(place_id);
