#!/usr/bin/env bash
# DB의 구조를 읽기만 해서 한 줄에 하나씩 적는다. 두 DB의 결과를 diff하면 한쪽에만 있는 표, 칸, 인덱스, 제약, 트리거, 함수, 확장, 설정이 나온다.
# 자료가 같은지는 snapshot.sh로 본다.
# 사용법: bash describe.sh <컨테이너> <사용자> <DB>
set -euo pipefail
export MSYS_NO_PATHCONV=1
docker exec -i -e PGOPTIONS="-c default_transaction_read_only=on" "$1" psql -v ON_ERROR_STOP=1 -U "$2" -d "$3" -qAt <<'SQL' | sort
-- 제약의 형 변환 표기와 괄호는 백업을 복원하면 뜻이 같아도 달라지므로 뺀다.
SET search_path = public;
SELECT '표 ' || relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind IN ('r', 'p', 'v', 'm');
SELECT format('칸 %s.%s %s%s %s', c.relname, a.attname, format_type(a.atttypid, a.atttypmod),
              CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END, regexp_replace(coalesce(pg_get_expr(d.adbin, d.adrelid), ''), '\s+', ' ', 'g'))
FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid LEFT JOIN pg_attrdef d ON d.adrelid = c.oid AND d.adnum = a.attnum
WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'p') AND a.attnum > 0 AND NOT a.attisdropped;
SELECT '인덱스 ' || indexdef FROM pg_indexes WHERE schemaname = 'public';
SELECT format('제약 %s.%s %s', conrelid::regclass, conname, 
              regexp_replace(pg_get_constraintdef(oid), '::(text|character varying)(\[\])?|[()]', '', 'g'))
FROM pg_constraint WHERE connamespace = 'public'::regnamespace AND conrelid <> 0 AND contype <> 'n';
SELECT '트리거 ' || pg_get_triggerdef(oid) || ' ' || tgenabled::text FROM pg_trigger WHERE NOT tgisinternal;
SELECT format('함수 %s %s', p.oid::regprocedure, md5(pg_get_functiondef(p.oid))) FROM pg_proc p
WHERE pronamespace = 'public'::regnamespace AND prokind <> 'a' AND NOT EXISTS (SELECT 1 FROM pg_depend WHERE objid = p.oid AND deptype = 'e');
SELECT '순번 ' || sequencename FROM pg_sequences WHERE schemaname = 'public';
SELECT '확장 ' || extname || ' ' || extversion FROM pg_extension;
SELECT format('DB 설정 %s', unnest(setconfig)) FROM pg_db_role_setting
WHERE setdatabase IN (0, (SELECT oid FROM pg_database WHERE datname = current_database()));
SELECT format('DB %s %s %s', pg_encoding_to_char(encoding), datcollate, datctype) FROM pg_database WHERE datname = current_database();
SELECT format('서버 설정 %s=%s', name, setting) FROM pg_settings
WHERE source NOT IN ('default', 'override', 'client', 'session') AND name NOT IN ('default_transaction_read_only', 'application_name');
SQL
