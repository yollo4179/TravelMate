#!/usr/bin/env bash
# 적용이 끝난 복사본에서 되돌리기를 실제로 해 보고 걸린 시간을 적는다. 원본에는 접속하지 않는다.
# 앞에 서버만 옛 이미지로, 뒤에 DB까지 전부 되돌린다. old/에는 원본이 쓰던 커밋을, 이미지에는 rehearsal-old 이름표를 준비해 둔다.
# 사용법: REHEARSAL_DIR=... BACKUP_DIR=... APPLY_DATA_DIR=... bash rollback.sh <server|databases>
set -euo pipefail
export REHEARSAL_CODE=old REHEARSAL_TAG=rehearsal-old LANGSMITH_API_KEY=
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
compose+=(-f "$REPO_DIR/Docker/original-apply/rehearsal/own-models.compose.yml")
keep_and_rename() {
  docker exec -i tmr-searchdb psql -q -v ON_ERROR_STOP=1 --single-transaction -U travel_search -d template1 <<'SQL'
ALTER DATABASE travel_search_db RENAME TO travel_search_db_applied;
ALTER DATABASE travel_search_db_before RENAME TO travel_search_db;
SQL
}

server() {
  timed '되돌리기 A1 새 서버와 검색 서버 멈추기' docker stop tmr-server tmr-embedding
  # 옛 stack-up.sh는 알림용 SQL을 다시 실행해 알림을 새로 쌓으므로 쓰지 않는다.
  timed '되돌리기 A2 옛 검색 서버' "${compose[@]}" up -d --no-deps --wait embedding
  timed '되돌리기 A3 옛 서버' "${compose[@]}" up -d --no-deps --wait server
}
databases() {
  timed '되돌리기 B1 서버와 검색 서버 멈추기' docker stop tmr-server tmr-embedding
  timed '되돌리기 B2 장소 DB를 백업으로 바꾸기' bash "$apply_dir/swap-database.sh" tmr-postgres ssafy travel_db "$backups/travel_db.dump" travel_db_applied
  # 적용 때 남겨 둔 옛 검색 DB로 이름만 바꾼다. 17.12에서 백업을 복원한 DB는 17.10으로 돌아간 뒤 백업할 때 문제가 된다.
  timed '되돌리기 B3 검색 DB를 남겨 둔 옛 DB로 바꾸기' keep_and_rename
  timed '되돌리기 B4 옛 이미지와 설정으로 DB 켜기' "${compose[@]}" up -d --no-deps --wait postgres searchdb
  timed '되돌리기 B5 옛 검색 서버' "${compose[@]}" up -d --no-deps --wait embedding
  # 옛 서버는 여기서 켜지 않는다. 원본의 장소 DB에는 적용 전부터 planning_jobs 표가 없어 develop의 서버가 시작하지 못한다.
}
case ${1:?server 또는 databases를 주세요} in server|databases) "$1" ;; *) echo '모르는 방법입니다' >&2; exit 1 ;; esac
