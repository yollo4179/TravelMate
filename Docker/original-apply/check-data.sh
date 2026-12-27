#!/usr/bin/env bash
# 자료 폴더에 앱이 쓰는 표가 모두 있고 비어 있지 않은지 본다. DB에는 접속하지 않는다.
# 사용법: bash check-data.sh <export-data.sh가 만든 폴더>
set -euo pipefail
data=$1 here=$(cd "$(dirname "$0")" && pwd)
rows=$(awk '/^COPY public\./ {sub(/^public\./, "", $2); name = $2; count = 0; next}
            /^\\\.\r?$/ && name != "" {print name, count; name = ""; next}
            name != "" {count++}' "$data/places-data.sql")
wrong=()
while read -r table; do
  count=$(awk -v table="$table" '$1 == table {print $2}' <<<"$rows")
  [ -n "$count" ] || { wrong+=("$table: 자료에 표가 없음"); continue; }
  [ "$count" -gt 0 ] || wrong+=("$table: 비어 있음")
done < <(tr -d '\r' < "$here/data-tables.txt")
# 검색 자료의 수도 여기서 본다. 한 종류라도 0이면 추천에 쓸 것이 빠졌다는 뜻이다.
counts=$(tr -d '\r' < "$data/expected-counts.txt")
for name in $(grep -oE "SELECT '[a-z_]+'" "$here/counts.sh" | tr -d "'" | cut -d' ' -f2); do
  [ "$(awk -v name="$name" '$1 == name {print $2}' <<<"$counts")" -gt 0 ] 2> /dev/null || wrong+=("$name: 수가 없거나 0")
done
[ ${#wrong[@]} -eq 0 ] || { printf '%s\n' "${wrong[@]}" >&2; exit 1; }
