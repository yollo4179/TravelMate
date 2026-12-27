# 연습 스크립트가 함께 쓰는 설정. 비밀번호와 JWT_SECRET은 연습 컨테이너에서만 쓰는 가짜 값이다.
export MSYS_NO_PATHCONV=1
source "$(dirname "${BASH_SOURCE[0]}")/../target.sh"
repo_dir=$(cd "$apply_dir/../.." && pwd)
# 볼륨 이름의 앞부분. 지난 연습의 볼륨을 지우지 않고 새로 연습하려면 다른 이름을 준다.
project=${REHEARSAL_PROJECT:-tmrehearsal}
work=${REHEARSAL_DIR:?저장소 밖의 연습 폴더를 주세요. new/에 적용할 커밋을 git archive로 풀어 둔다}
backups=${BACKUP_DIR:?원본 백업이 있는 폴더를 주세요}
native() { if command -v cygpath > /dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
REPO_DIR=$(native "$repo_dir"); STACK_STATE_DIR=$(native "$work/state"); export REPO_DIR STACK_STATE_DIR
export FASTAPI_DB_PASSWORD=rehearsal-only JWT_SECRET=${JWT_SECRET-rehearsal-only-secret-rehearsal-only-secret}
: > "$work/empty.env"
stack() {
  local code=$(native "$work/$1/Docker"); shift
  docker compose -p "$project" --env-file "$(native "$work/empty.env")" -f "$code/docker-compose.yml" -f "$code/docker-compose.stack.yml" \
    -f "$code/docker-compose.kafka.yml" -f "$REPO_DIR/Docker/original-apply/rehearsal/compose.yml" "$@"
}
