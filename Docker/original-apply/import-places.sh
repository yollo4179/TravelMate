#!/usr/bin/env bash
# 확인이 끝난 장소, 지역, 별칭, 방문 조건, 휴관 자료를 장소 DB에 한 번에 넣는다. 중간에 실패하면 아무것도 바뀌지 않는다.
# 먼저 Docker/migrations를 모두 적용하고 서버를 멈춘다. 자료 파일은 export-data.sh가 만든다.
# 사용법: bash import-places.sh <컨테이너> <사용자> <DB> <places-data.sql>
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cat "$here/places-before-import.sql" "$4" "$here/places-after-import.sql" \
  | docker exec -i "$1" psql -q -v ON_ERROR_STOP=1 --single-transaction -U "$2" -d "$3"
