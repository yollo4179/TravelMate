-- 이 표가 생기기 전에 만든 DB용. 새로 만드는 DB는 Docker/init/01-schema.sql에서 만든다.
CREATE TABLE IF NOT EXISTS tour_api_raw (
    tour_content_id       VARCHAR(50) PRIMARY KEY,
    tour_content_type_id  VARCHAR(10) NOT NULL,
    raw_list              JSONB,
    raw_common            JSONB,
    raw_info              JSONB,
    fetched_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at          TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_tour_api_raw_unprocessed ON tour_api_raw (fetched_at) WHERE processed_at IS NULL;
