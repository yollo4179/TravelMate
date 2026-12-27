#!/usr/bin/env bash
# 원본 백업으로 연습용 복사본을 만든다. 원본에는 접속하지 않는다. 다 되면 적용 전 원본과 같은 설정으로 DB 두 개가 떠 있다.
# 이어서 원본에 쓸 스크립트를 대상만 바꿔 그대로 실행한다: ../apply.sh target.sh ..., start.sh, ../rollback.sh target.sh ...
# 사용법: REHEARSAL_DIR=... BACKUP_DIR=... bash prepare.sh
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
if docker volume ls -q | grep -q "^${project}_"; then stop "지난 연습의 볼륨(${project}_*)이 남아 있습니다. REHEARSAL_PROJECT로 다른 이름을 주세요"; fi
make_init_files
# 설정 확인을 시험할 가짜 설정. 서버에는 start.sh가 진짜 값을 준다.
printf '%s=fake\n' JWT_SECRET FASTAPI_DB_PASSWORD OPENAI_API_KEY OPENAI_MODEL OPENAI_MODEL_OUTPUT_LIMIT OPENAI_LIMITS_MODEL OPENAI_LIMITS_SOURCE \
  KAKAO_REST_API_KEY KAKAO_CLIENT_SECRET > "$work/runtime.env"
cat "$apply_dir/settings.env" >> "$work/runtime.env"
echo LANGCHAIN_API_KEY= > "$work/source.env"
for name in ca-bundle.pem java-cacerts gradle.properties; do cp "$repo_dir/Docker/build/stack/$name" "$work/state/$name"; done

for volume in pgdata stack_search_pgdata; do
  docker volume create --label com.docker.compose.project=$project --label "com.docker.compose.volume=$volume" "${project}_$volume" > /dev/null
done
old() { docker run -d --name "$1" --network none -e POSTGRES_USER="$2" -e POSTGRES_PASSWORD="$4" -e TZ=Asia/Seoul -v "$3:/var/lib/postgresql/data" pgvector/pgvector:pg17 > /dev/null; }
# 장소 DB 비밀번호는 docker-compose.stack.yml의 서버 설정과 같은 개발용 값이다.
old tmr-old-place ssafy "${project}_pgdata" ssafy; old tmr-old-search travel_search "${project}_stack_search_pgdata" "$FASTAPI_DB_PASSWORD"
restore() {
  until docker exec "$1" pg_isready -h 127.0.0.1 -U "$2" -q; do sleep 1; done
  docker exec "$1" createdb -U "$2" -T template0 "$3"
  docker exec -i "$1" pg_restore -U "$2" -d "$3" --exit-on-error < "$backups/$3.dump"
}
restore tmr-old-place ssafy travel_db; restore tmr-old-search travel_search travel_search_db
docker stop tmr-old-search tmr-old-place > /dev/null
docker rm tmr-old-search tmr-old-place > /dev/null
source "$(dirname "${BASH_SOURCE[0]}")/target.sh"
old_compose up -d --no-deps --wait postgres searchdb
