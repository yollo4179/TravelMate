#!/usr/bin/env bash
# 확인이 끝난 자료를 장소 DB와 검색 DB에 넣는다. 서버는 켜지 않는다. 수가 기대와 다르면 스스로 멈춘다.
# 원본에는 주인이 승인한 뒤에만 쓴다. 전체 순서와 앞뒤로 할 일은 README.md에 있다.
# 사용법: bash apply.sh <대상 파일> <export-data.sh가 만든 폴더> <저장소 밖의 빈 백업 폴더>
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/target.sh"
data=${2:?자료 폴더를 주세요} backup=${3:?백업 폴더를 주세요}
source "$1"
(cd "$data" && sha256sum --quiet -c SHA256SUMS) || stop '자료 파일이 만들 때와 다릅니다'
[ -s "$data/expected-counts.txt" ] || stop '자료 폴더에 expected-counts.txt가 없습니다. export-data.sh로 다시 만드세요'
bash "$apply_dir/check-data.sh" "$data" || stop '필요한 자료가 없습니다. 아무것도 바꾸지 않았습니다'
mkdir -p "$backup"
case "$(cd "$backup" && pwd)/" in "$(cd "$apply_dir/../.." && pwd)/"*) stop '백업은 저장소 밖에 두세요' ;; esac
[ -z "$(ls -A "$backup")" ] || stop '백업 폴더가 비어 있지 않습니다'
check_settings || stop '설정이 정한 것과 다릅니다. README.md의 설정을 먼저 넣으세요'
make_init_files
confirm_target 적용
# 표를 만들 SQL이 빠졌으면 자료를 넣다가 멈추게 된다. 대상에도 없고 만들 SQL도 없는 표를 먼저 찾는다.
created=$(grep -oE '20[0-9]{6}[a-z]?_[a-z_]+' "$apply_dir/migrate-places.sh" | while read -r name; do cat "$apply_dir/../migrations/$name.sql"; done)
existing=$(docker exec "${place[0]}" psql -U "${place[1]}" -d "${place[2]}" -Atc "SELECT tablename FROM pg_tables WHERE schemaname = 'public'")
while read -r table; do
  grep -qxF "$table" <<<"$existing" || grep -qE "CREATE TABLE (IF NOT EXISTS )?$table\b" <<<"$created" || stop "$table 표가 대상에 없고 만드는 SQL도 migrate-places.sh에 없습니다"
done < <(tr -d '\r' < "$apply_dir/data-tables.txt")
# 지난번 DB가 남아 있으면 이번에 되돌릴 때 이름이 겹쳐 실패한다. 서비스를 멈추기 전에 알린다. 지우지는 않는다.
for target in "${place[*]}" "${search[*]}"; do
  read -r container user database <<<"$target"
  kept=$(docker exec "$container" psql -U "$user" -d template1 -Atc "SELECT string_agg(datname, ', ') FROM pg_database WHERE datname IN ('${database}_applied', '${database}_before')")
  [ -z "$kept" ] || stop "$container에 지난번에 남긴 DB가 있습니다($kept). 확인한 뒤 다른 이름으로 바꾸세요"
done

dump() { docker exec "$1" pg_dump -U "$2" -d "$3" -Fc > "$backup/$3.dump"; }
timed '1 서버와 검색 서버 멈추기' stop_services
timed '1 백업: 장소 DB' dump "${place[@]}"
timed '1 백업: 검색 DB' dump "${search[@]}"
(cd "$backup" && sha256sum ./*.dump > SHA256SUMS)
timed '2 장소 DB에 표와 열 추가' bash "$apply_dir/migrate-places.sh" "${place[@]}"
timed '3 장소 자료 넣기' bash "$apply_dir/import-places.sh" "${place[@]}" "$data/places-data.sql"
timed '4 검색 DB를 PostGIS 이미지로 교체' new_compose up -d --no-deps --wait searchdb
timed '5 검색 자료 바꾸기' bash "$apply_dir/swap-database.sh" "${search[@]}" "$data/travel_search_after.dump" "${search[2]}_before"
echo '[6 수 맞춰 보기]'
bash "$apply_dir/check-counts.sh" "$data/expected-counts.txt" "${place[@]}" "${search[@]}"
timed '7 장소 DB 컨테이너를 새 설정으로 다시 만들기' new_compose up -d --no-deps --wait postgres
echo '자료 적용이 끝났습니다. 다음: 설정을 확인하고 서버를 켭니다'
