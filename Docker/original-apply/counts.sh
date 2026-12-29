#!/usr/bin/env bash
# 추천에 쓰는 자료의 수를 읽기만 해서 "이름 수"로 적는다. 자료를 만들 때와 적용한 뒤에 같은 방법으로 센다.
# 사용법: bash counts.sh <장소 DB 컨테이너> <사용자> <DB> <검색 DB 컨테이너> <사용자> <DB>
set -euo pipefail
export MSYS_NO_PATHCONV=1
query() { docker exec -i -e PGOPTIONS="-c default_transaction_read_only=on" "$1" psql -v ON_ERROR_STOP=1 -U "$2" -d "$3" -At -F ' '; }
query "$1" "$2" "$3" <<'SQL'
SELECT 'places', count(*) FROM places WHERE status = 'ACTIVE';
SELECT 'closures', count(*) FROM place_closures;
SELECT 'visit_conditions', count(*) FROM place_visit_conditions;
SELECT 'aliases', count(*) FROM place_alias;
SELECT 'accessibility_raw', count(*) FROM tour_accessibility_raw;
SELECT 'walkable', count(*) FROM place_walkable;
SQL
query "$4" "$5" "$6" <<'SQL'
SELECT 'searchable_places', count(*) FROM place_embeddings WHERE document_status = 'READY';
WITH reviews AS (
    SELECT place_id FROM place_active_chunks
    JOIN retrieval_chunks USING (chunk_id)
    JOIN retrieval_source_versions s USING (source_id, source_version)
    WHERE s.document->>'source_type' = 'web_excerpt'
)
SELECT 'reviews', count(*) FROM reviews UNION ALL SELECT 'reviewed_places', count(DISTINCT place_id) FROM reviews ORDER BY 1 DESC;
SQL
