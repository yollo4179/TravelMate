#!/usr/bin/env bash
# 백업 파일을 새 DB로 복원한 뒤 이름만 바꿔 끼운다. 쓰던 DB는 지우지 않고 <보관 이름>으로 남겨 바로 되돌릴 수 있다.
# 검색 DB를 새 자료로 바꿀 때와, 적용을 취소하고 백업으로 돌아갈 때 모두 쓴다. 서버와 검색 서버를 멈춘 뒤 실행한다.
# 사용법: bash swap-database.sh <컨테이너> <사용자> <DB> <백업 파일> <보관 이름>
set -euo pipefail
container=$1 user=$2 database=$3 dump=$4 kept=$5
sql() { docker exec -i "$container" psql -q -v ON_ERROR_STOP=1 -U "$user" -d "$1" -At -c "$2"; }
if [ -n "$(sql template1 "SELECT 1 FROM pg_database WHERE datname IN ('$kept', '${database}_incoming')")" ]; then
  echo "$kept 또는 ${database}_incoming DB가 이미 있습니다" >&2; exit 1
fi
sql template1 "CREATE DATABASE ${database}_incoming TEMPLATE template0"
docker exec -i "$container" pg_restore -U "$user" -d "${database}_incoming" --no-owner --exit-on-error < "$dump"
sql "${database}_incoming" "ANALYZE"
# 접속이 남아 있으면 이름을 바꾸지 않고 실패한다. 쓰는 중인 서버의 연결을 끊지 않기 위해서다.
docker exec -i "$container" psql -q -v ON_ERROR_STOP=1 --single-transaction -U "$user" -d template1 <<SQL
ALTER DATABASE $database RENAME TO $kept;
ALTER DATABASE ${database}_incoming RENAME TO $database;
SQL
