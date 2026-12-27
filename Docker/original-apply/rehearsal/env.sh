# 연습 스크립트가 함께 쓰는 설정. 비밀번호와 JWT_SECRET은 연습 컨테이너에서만 쓰는 가짜 값이다.
export MSYS_NO_PATHCONV=1
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
apply_dir=$(cd "$here/.." && pwd)
repo_dir=$(cd "$here/../../.." && pwd)
work=${REHEARSAL_DIR:?저장소 밖의 연습 폴더를 주세요. new/에 적용할 커밋을 git archive로 풀어 둔다}
backups=${BACKUP_DIR:?원본 백업이 있는 폴더를 주세요}
data=${APPLY_DATA_DIR:?export-data.sh가 만든 폴더를 주세요}
native() { if command -v cygpath > /dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
REPO_DIR=$(native "$repo_dir"); STACK_STATE_DIR=$(native "$work/state"); export REPO_DIR STACK_STATE_DIR
export FASTAPI_DB_PASSWORD=rehearsal-only JWT_SECRET=${JWT_SECRET-rehearsal-only-secret-rehearsal-only-secret}
code=$(native "$work/${REHEARSAL_CODE:-new}/Docker")
: > "$work/empty.env"
compose=(docker compose -p tmrehearsal --env-file "$(native "$work/empty.env")"
  -f "$code/docker-compose.yml" -f "$code/docker-compose.stack.yml" -f "$code/docker-compose.kafka.yml"
  -f "$REPO_DIR/Docker/original-apply/rehearsal/compose.yml")
timed() {
  local name=$1 started code=0; shift; started=$(date +%s%N)
  "$@" > "$work/step.log" 2>&1 || code=$?
  echo "[$name] $(( ($(date +%s%N) - started) / 1000000 ))ms"
  [ "$code" = 0 ] || { tail -20 "$work/step.log" >&2; exit "$code"; }
}
dump() { docker exec "$1" pg_dump -U "$2" -d "$3" -Fc > "$4"; }
