# 실제로 쓰는 원본. 주인이 승인한 뒤에만 쓴다.
place=(travel-postgres ssafy travel_db)
search=(travelmate-search-postgres travel_search travel_search_db)
services=(travelmate-server travelmate-embedding)
stack() (
  source "$1/Docker/stack-common.sh"
  "${compose[@]}" -f "$compose_repo_dir/Docker/docker-compose.stack.gpu.yml" "${@:2}"
)
new_compose() { stack "$apply_dir/../.." "$@"; }
# 옛 코드도 지금 쓰는 비밀번호와 설정으로 켠다. 이미지는 적용 전에 before-apply로 남겨 둔 것이다.
old_compose() {
  export STACK_STATE_DIR="$apply_dir/../build/stack" OLD_IMAGE_TAG=before-apply
  stack "$old_code" -f "$(cygpath -m "$apply_dir" 2> /dev/null || echo "$apply_dir")/old-images.compose.yml" "$@"
}
check_settings() { bash "$apply_dir/check-settings.sh" "$apply_dir/../build/stack/runtime.env" "$apply_dir/../../.env"; }
