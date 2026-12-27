#!/usr/bin/env bash
# 시험 DB에서 확인이 끝난 장소 자료와 검색 DB를 파일로 만들고, 적용한 뒤 맞춰 볼 수를 함께 적는다. 시험 계정과 작업 기록은 넣지 않는다.
# 장소나 후기를 더할 때마다 이 파일만 새 폴더로 다시 실행하면 된다. 순서는 README.md에 있다.
# 검색 DB 파일에는 후기 원문이 있으므로 저장소 밖에 둔다.
# 사용법: bash export-data.sh <저장소 밖의 빈 폴더>
set -euo pipefail
export MSYS_NO_PATHCONV=1
out=$1 here=$(cd "$(dirname "$0")" && pwd)
container=${TEST_DB_CONTAINER:-travelmate-postgis-test} user=${TEST_DB_USER:-travel_search}
place_db=${TEST_PLACE_DB:-travel_db_test} search_db=${TEST_SEARCH_DB:-travel_search_after}
mkdir -p "$out"
case "$(cd "$out" && pwd)/" in "$(cd "$here/../.." && pwd)/"*) echo '저장소 밖 폴더를 주세요' >&2; exit 1 ;; esac
[ -z "$(ls -A "$out")" ] || { echo '빈 폴더를 주세요. 앞서 만든 자료를 덮어쓰지 않습니다' >&2; exit 1; }
ids() { docker exec "$container" psql -v ON_ERROR_STOP=1 -U "$user" -d "$1" -At -c "$2"; }
# 장소 DB에만 넣고 색인하지 않은 장소가 있으면 적용한 뒤 검색에 나오지 않는다.
if ! diff <(ids "$place_db" "SELECT id FROM places WHERE status = 'ACTIVE' ORDER BY id") \
          <(ids "$search_db" "SELECT place_id FROM place_embeddings WHERE document_status = 'READY' ORDER BY place_id") > /dev/null; then
  echo '쓰는 장소와 검색할 수 있는 장소가 다릅니다. 색인을 끝낸 뒤 다시 만드세요' >&2; exit 1
fi
tables=(legal_districts legal_district_names places place_alias place_corrections place_merged_contents
        place_programs place_visit_conditions place_closures tour_api_raw)
export_db() { docker exec -e PGOPTIONS="-c default_transaction_read_only=on" "$container" pg_dump -U "$user" "$@"; }
export_db -d "$place_db" --data-only "${tables[@]/#/--table=public.}" > "$out/places-data.sql"
export_db -d "$search_db" -Fc > "$out/travel_search_after.dump"
bash "$here/counts.sh" "$container" "$user" "$place_db" "$container" "$user" "$search_db" | tee "$out/expected-counts.txt"
(cd "$out" && sha256sum places-data.sql travel_search_after.dump expected-counts.txt | tee SHA256SUMS)
