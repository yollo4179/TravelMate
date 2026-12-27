#!/usr/bin/env bash
# 원본 백업으로 만든 새 컨테이너에 적용 순서를 처음부터 끝까지 실행하고 단계마다 걸린 시간을 적는다. 원본에는 접속하지 않는다.
# 사용법: REHEARSAL_DIR=... BACKUP_DIR=... APPLY_DATA_DIR=... bash apply.sh
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
if docker volume ls -q | grep -q '^tmrehearsal_'; then echo '지난 연습의 볼륨이 남아 있습니다' >&2; exit 1; fi
mkdir -p "$work/state/init" "$work/backup"
# stack-up.sh가 새 DB용으로 복사해 두는 파일. 이미 있는 볼륨에서는 실행되지 않지만, 자리가 없으면 컨테이너가 뜨지 않는다.
for target in 02-planning-context 04-plan-character-emotion 05-lili-dialogue-and-recommendation-jobs 06-planning-job-failure-dialogue \
              07-place-districts-and-status 08-place-visit-conditions 09-place-corrections 10-place-closures; do : > "$work/state/init/$target.sql"; done
for name in ca-bundle.pem java-cacerts gradle.properties; do cp "$repo_dir/Docker/build/stack/$name" "$work/state/$name"; done

for volume in pgdata stack_search_pgdata; do
  docker volume create --label com.docker.compose.project=tmrehearsal --label "com.docker.compose.volume=$volume" "tmrehearsal_$volume" > /dev/null
done
old() { docker run -d --name "$1" --network none -e POSTGRES_USER="$2" -e POSTGRES_PASSWORD="$4" -e TZ=Asia/Seoul -v "$3:/var/lib/postgresql/data" pgvector/pgvector:pg17 > /dev/null; }
# 장소 DB 비밀번호는 docker-compose.stack.yml의 서버 설정과 같은 개발용 값이다.
old tmr-old-place ssafy tmrehearsal_pgdata ssafy; old tmr-old-search travel_search tmrehearsal_stack_search_pgdata "$FASTAPI_DB_PASSWORD"
restore() {
  until docker exec "$1" pg_isready -h 127.0.0.1 -U "$2" -q; do sleep 1; done
  docker exec "$1" createdb -U "$2" -T template0 "$3"
  docker exec -i "$1" pg_restore -U "$2" -d "$3" --exit-on-error < "$backups/$3.dump"
}
restore tmr-old-place ssafy travel_db; restore tmr-old-search travel_search travel_search_db

timed '1 백업: 장소 DB' dump tmr-old-place ssafy travel_db "$work/backup/travel_db.dump"
timed '1 백업: 검색 DB' dump tmr-old-search travel_search travel_search_db "$work/backup/travel_search_db.dump"
timed '2 장소 DB에 표와 열 추가' bash "$apply_dir/migrate-places.sh" tmr-old-place ssafy travel_db
timed '3 장소 자료 넣기' bash "$apply_dir/import-places.sh" tmr-old-place ssafy travel_db "$data/places-data.sql"
docker rm -f tmr-old-search tmr-old-place > /dev/null
timed '4 검색 DB를 PostGIS 이미지로 교체' "${compose[@]}" up -d --wait searchdb
timed '5 검색 자료 바꾸기' bash "$apply_dir/swap-database.sh" tmr-searchdb travel_search travel_search_db "$data/travel_search_after.dump" travel_search_db_before
timed '6 장소 DB 컨테이너를 새 설정으로 다시 만들기' "${compose[@]}" up -d --wait postgres
