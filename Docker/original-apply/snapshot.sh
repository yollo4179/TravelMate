#!/usr/bin/env bash
# DB의 지금 상태를 읽기만 해서 한 줄에 하나씩 적는다. 두 결과를 diff하면 행, 구조, 순번, 확장이 달라졌는지 알 수 있다.
# 내용은 해시로만 적으므로 사용자 정보가 출력에 남지 않는다.
# 사용법: bash snapshot.sh <컨테이너> <사용자> <DB>
set -euo pipefail
container=$1 user=$2 database=$3
export MSYS_NO_PATHCONV=1
run() { docker exec -i -e PGOPTIONS="-c default_transaction_read_only=on -c search_path=public -c TimeZone=UTC" "$container" "$@"; }
query() { run psql -v ON_ERROR_STOP=1 -U "$user" -d "$database" -At -c "$1"; }

query "SELECT 'extension ' || extname || ' ' || extversion FROM pg_extension ORDER BY 1"
query "SELECT 'sequence ' || sequencename || ' ' || coalesce(last_value::text, '-') FROM pg_sequences ORDER BY 1"
table_digests=$(query "
  SELECT string_agg(format(
      'SELECT %L || count(*) || '' '' || coalesce(md5(string_agg(md5(t::text), '''' ORDER BY md5(t::text))), ''-'') FROM %I t',
      'table ' || tablename || ' ', tablename), ' UNION ALL ' ORDER BY tablename)
  FROM pg_tables WHERE schemaname = 'public'")
query "SELECT * FROM ($table_digests) digests ORDER BY 1"
# CHECK의 ANY(ARRAY[...])는 백업을 복원하면 뜻은 같고 형 변환 표기만 달라지므로 그 표기를 빼고 비교한다.
# pg_dump가 실행마다 새로 만드는 \restrict 토큰과 서버 버전 주석은 구조가 아니므로 뺀다.
schema=$(run pg_dump -U "$user" -d "$database" --schema-only --no-owner --no-privileges | grep -vE '^(\\(un)?restrict |--|$)' \
  | sed -E '/ CHECK \(|^ *WHEN /{s/::(text|character varying)(\[\])?//g; s/[()]//g}')
echo "schema $(sha256sum <<<"$schema" | cut -d' ' -f1) indexes=$(grep -c 'INDEX ' <<<"$schema" || true) constraints=$(grep -c 'CONSTRAINT ' <<<"$schema" || true) triggers=$(grep -c 'CREATE TRIGGER' <<<"$schema" || true)"
