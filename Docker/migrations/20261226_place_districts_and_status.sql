-- TourAPI가 옛 지역 코드(areacode)를 비우고 법정동 코드로 옮겨서, 장소와 지역 이름을 새 코드로 잇는다.
-- 코드와 이름은 여기에 적지 않는다. 수집할 때 TourAPI 코드표(ldongCode2)를 받아 채운다.
BEGIN;

-- TourAPI 코드표를 받은 그대로 둔 표. code = 시도 코드 + 시군구 코드(종로구 11110, 세종 3611036110).
CREATE TABLE IF NOT EXISTS legal_districts (
    code           VARCHAR(10) PRIMARY KEY,
    region_code    VARCHAR(5)   NOT NULL,
    district_code  VARCHAR(5)   NOT NULL,
    region_name    VARCHAR(100) NOT NULL,
    district_name  VARCHAR(100) NOT NULL,
    synced_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (code = region_code || district_code)
);

-- 사람이 말하는 이름과 코드의 연결. 행정구역이 합쳐지거나 나뉘면 옛 이름 하나가 여러 코드를 가리킨다.
--   전남광주통합특별시: ('광주', '동') → 12210, ('전남', '목포') → 12110. '광주'만 말하면 광주였던 구 전체가 된다.
--   인천 개편: 옛 '중구'처럼 여러 구로 나뉜 이름은 코드마다 한 행씩 넣는다.
-- SHORT는 코드표를 받을 때 자동으로 채우고, 공식 이름이 바뀌면 이전 이름은 FORMER로 남는다.
CREATE TABLE IF NOT EXISTS legal_district_names (
    region_name    VARCHAR(100) NOT NULL,
    district_name  VARCHAR(100) NOT NULL,
    code           VARCHAR(10)  NOT NULL REFERENCES legal_districts(code),
    kind           VARCHAR(10)  NOT NULL CHECK (kind IN ('SHORT', 'FORMER')),
    PRIMARY KEY (region_name, district_name, code)
);
CREATE INDEX IF NOT EXISTS idx_legal_district_names_code ON legal_district_names (code);

ALTER TABLE places ADD COLUMN IF NOT EXISTS legal_district_code VARCHAR(10) REFERENCES legal_districts(code);
CREATE INDEX IF NOT EXISTS idx_places_legal_district_code ON places (legal_district_code);

-- TourAPI에서 삭제된 장소는 저장된 일정이 가리킬 수 있어 지우지 않고, 추천에서만 뺀다.
ALTER TABLE places ADD COLUMN IF NOT EXISTS status VARCHAR(10) NOT NULL DEFAULT 'ACTIVE'
    CHECK (status IN ('ACTIVE', 'INACTIVE'));
-- 상위 장소(창경궁 ← 창경궁 홍화문). 사람이 확인한 관계만 넣는다.
ALTER TABLE places ADD COLUMN IF NOT EXISTS parent_place_id BIGINT REFERENCES places(id);

-- 같은 장소라 합친 TourAPI contentid. 수집할 때 이미 있는 장소로 봐서 다시 추가하지 않는다.
CREATE TABLE IF NOT EXISTS place_merged_contents (
    tour_content_id  VARCHAR(50) PRIMARY KEY,
    place_id         BIGINT      NOT NULL REFERENCES places(id) ON DELETE CASCADE,
    source           TEXT        NOT NULL,
    merged_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 별칭. 같은 별칭을 가진 장소가 여러 곳일 수 있어 normalized_alias는 UNIQUE가 아니다.
CREATE TABLE IF NOT EXISTS place_alias (
    place_id          BIGINT       NOT NULL REFERENCES places(id) ON DELETE CASCADE,
    alias             VARCHAR(200) NOT NULL,
    normalized_alias  VARCHAR(200) NOT NULL,
    type              VARCHAR(20)  NOT NULL CHECK (type IN ('BASE_NAME', 'ALT_NAME')),
    source            TEXT         NOT NULL,
    PRIMARY KEY (place_id, type, normalized_alias)
);
CREATE INDEX IF NOT EXISTS idx_place_alias_normalized ON place_alias (normalized_alias);

-- 검색 DB로 보내는 변경 이벤트에 지역 코드를 넣고, 비활성 장소는 삭제로 알려 검색에서 빼게 한다. 나머지는 20261025_place_recommendation_messaging.sql과 같다.
CREATE OR REPLACE FUNCTION enqueue_place_change()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    changed_place RECORD;
    next_version BIGINT;
    change_type VARCHAR(32);
    snapshot JSONB;
    generated_event_id UUID := gen_random_uuid();
BEGIN
    IF TG_OP = 'DELETE' THEN
        changed_place := OLD;
        next_version := OLD.content_version + 1;
        change_type := 'PLACE_DELETED';
        snapshot := NULL;
    ELSIF NEW.status = 'INACTIVE' THEN
        changed_place := NEW;
        next_version := NEW.content_version;
        change_type := 'PLACE_DELETED';
        snapshot := NULL;
    ELSE
        changed_place := NEW;
        next_version := NEW.content_version;
        change_type := 'PLACE_UPSERTED';
        snapshot := jsonb_build_object(
            'name', NEW.name,
            'description', NEW.description,
            'region', NEW.region,
            'city', NEW.city,
            'legal_district_code', NEW.legal_district_code,
            'category', NEW.category,
            'source_category', NEW.source_category,
            'latitude', NEW.latitude,
            'longitude', NEW.longitude,
            'tour_content_id', NEW.tour_content_id,
            'image_url', NEW.image_url,
            'homepage_url', NEW.homepage_url
        );
    END IF;

    INSERT INTO place_change_outbox (event_id, place_id, source_version, event_type, payload)
    VALUES (
        generated_event_id,
        changed_place.id,
        next_version,
        change_type,
        jsonb_build_object(
            'schema_version', 1,
            'event_id', generated_event_id,
            'event_type', change_type,
            'place_id', changed_place.id,
            'source_version', next_version,
            'occurred_at', now(),
            'source', snapshot
        )
    );
    RETURN NULL;
END;
$$;

COMMIT;
