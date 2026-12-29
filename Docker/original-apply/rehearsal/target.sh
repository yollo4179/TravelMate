# 연습용 복사본. 원본과 컨테이너 이름, 볼륨, 네트워크가 모두 다르다. env.sh의 환경 변수가 있어야 한다.
source "$apply_dir/rehearsal/env.sh"
place=(tmr-postgres ssafy travel_db)
search=(tmr-searchdb travel_search travel_search_db)
services=(tmr-server tmr-embedding)
new_compose() { stack new "$@"; }
# GPU 메모리가 모자라 옛 검색 서버는 제 모델을 CPU로 올린다.
old_compose() {
  export OLD_IMAGE_TAG=rehearsal-old LANGSMITH_API_KEY=
  stack old -f "$REPO_DIR/Docker/original-apply/rehearsal/own-models.compose.yml" -f "$REPO_DIR/Docker/original-apply/old-images.compose.yml" "$@"
}
check_settings() { bash "$apply_dir/check-settings.sh" "$work/runtime.env" "$work/source.env"; }
