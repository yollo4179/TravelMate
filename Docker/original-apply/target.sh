# apply.sh와 rollback.sh가 함께 쓰는 부분. 대상 파일은 어느 컨테이너와 DB를 바꿀지 정한다.
# 대상 파일이 정하는 것: place, search(컨테이너 사용자 DB), services(멈출 서버와 검색 서버), new_compose, old_compose, check_settings 함수.
apply_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
export MSYS_NO_PATHCONV=1
timed() {
  local name=$1 started=$(date +%s%N); shift
  "$@" > /dev/null
  echo "[$name] $(( ($(date +%s%N) - started) / 1000000 ))ms"
}
stop() { echo "멈춤: $1" >&2; exit 1; }
# 다른 DB를 바꾸지 않도록, 바꿀 컨테이너와 DB 이름을 사람이 직접 적어야 다음으로 간다.
confirm_target() {
  local expected="${place[0]}/${place[2]} ${search[0]}/${search[2]}" typed
  docker inspect "${place[0]}" "${search[0]}" > /dev/null || stop '바꿀 컨테이너가 없습니다'
  echo "$1 대상을 확인합니다. 대상 DB 두 개를 '컨테이너/DB 컨테이너/DB' 모양으로 직접 적어 주세요 (장소 DB 먼저)." >&2
  read -r typed || true
  [ "$typed" = "$expected" ] || stop "적은 이름이 이 대상과 다릅니다. 아무것도 바꾸지 않았습니다"
}
# compose가 init 폴더에 하나씩 끼우는 파일. 자리가 없으면 DB 컨테이너가 뜨지 않는다. 이미 있는 볼륨에서는 실행되지 않고, stack-up.sh가 내용을 채운다.
make_init_files() {
  local folder="${STACK_STATE_DIR:-$apply_dir/../build/stack}/init" name
  mkdir -p "$folder"
  for name in 02-planning-context 04-plan-character-emotion 05-lili-dialogue-and-recommendation-jobs 06-planning-job-failure-dialogue \
              07-place-districts-and-status 08-place-visit-conditions 09-place-corrections 10-place-closures; do
    [ -e "$folder/$name.sql" ] || : > "$folder/$name.sql"
  done
}
stop_services() {
  local name
  for name in "${services[@]}"; do
    if [ -n "$(docker ps -q --filter "name=^$name$")" ]; then docker stop "$name"; fi
  done
}
