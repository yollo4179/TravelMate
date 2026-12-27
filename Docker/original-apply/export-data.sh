#!/usr/bin/env bash
# 시험 DB에서 확인이 끝난 장소 자료와 검색 DB를 파일로 만든다. 시험 계정과 작업 기록은 넣지 않는다.
# 검색 DB 파일에는 후기 원문이 있으므로 저장소 밖에 둔다.
# 사용법: bash export-data.sh <저장소 밖 폴더>
set -euo pipefail
export MSYS_NO_PATHCONV=1
out=$1 container=${TEST_DB_CONTAINER:-travelmate-postgis-test} user=${TEST_DB_USER:-travel_search}
case "$(cd "$out" && pwd)/" in "$(cd "$(dirname "$0")/../.." && pwd)/"*) echo '저장소 밖 폴더를 주세요' >&2; exit 1 ;; esac
tables=(legal_districts legal_district_names places place_alias place_corrections place_merged_contents
        place_programs place_visit_conditions place_closures tour_api_raw)
export_db() { docker exec -e PGOPTIONS="-c default_transaction_read_only=on" "$container" pg_dump -U "$user" "$@"; }
export_db -d travel_db_test --data-only "${tables[@]/#/--table=public.}" > "$out/places-data.sql"
export_db -d travel_search_after -Fc > "$out/travel_search_after.dump"
(cd "$out" && sha256sum places-data.sql travel_search_after.dump | tee SHA256SUMS)
