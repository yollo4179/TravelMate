#!/usr/bin/env bash
# 적용을 되돌린다. server는 자료를 그대로 두고 서버와 검색 서버만 옛 이미지로, databases는 두 DB까지 적용 전으로 돌린다.
# databases로 되돌리면 적용 뒤에 생긴 사용자 자료는 쓰던 DB(<이름>_applied)에만 남는다. DB는 지우지 않는다.
# 옛 stack-up.sh는 알림용 SQL을 다시 실행해 장소 알림을 새로 쌓으므로 쓰지 않는다.
# 사용법: bash rollback.sh <대상 파일> server|databases <적용 전 커밋을 푼 폴더> [databases일 때 apply.sh의 백업 폴더]
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/target.sh"
mode=${2:?server 또는 databases를 주세요} old_code=${3:?적용 전 커밋을 git archive로 푼 폴더를 주세요} backup=${4-}
source "$1"
case $mode in
  server) ;;
  databases) (cd "${backup:?databases에는 apply.sh의 백업 폴더가 필요합니다}" && sha256sum --quiet -c SHA256SUMS) || stop '백업 파일이 만들 때와 다릅니다' ;;
  *) stop '모르는 방법입니다' ;;
esac
# 옛 이미지가 없으면 서비스를 멈춘 뒤에야 알게 되므로 먼저 확인한다.
old_image() { old_compose config --images "$1" | grep "^travelmate-$1:"; }
docker image inspect "$(old_image embedding)" > /dev/null || stop '옛 검색 서버 이미지가 없습니다'
confirm_target "되돌리기($mode)"

rename_search() {
  docker exec -i "${search[0]}" psql -q -v ON_ERROR_STOP=1 --single-transaction -U "${search[1]}" -d template1 <<SQL
ALTER DATABASE ${search[2]} RENAME TO ${search[2]}_applied;
ALTER DATABASE ${search[2]}_before RENAME TO ${search[2]};
SQL
}
timed '1 서버와 검색 서버 멈추기' stop_services
if [ "$mode" = databases ]; then
  timed '2 장소 DB를 백업으로 바꾸기' bash "$apply_dir/swap-database.sh" "${place[@]}" "$backup/${place[2]}.dump" "${place[2]}_applied"
  # 17.12에서 백업을 복원한 DB는 17.10으로 돌아간 뒤 백업할 때 문제가 되므로, 남겨 둔 옛 DB로 이름만 바꾼다.
  timed '3 검색 DB를 남겨 둔 옛 DB로 바꾸기' rename_search
  timed '4 옛 이미지와 설정으로 DB 켜기' old_compose up -d --no-deps --wait postgres searchdb
fi
timed '5 옛 검색 서버' old_compose up -d --no-deps --wait embedding
# 적용 전 장소 DB에는 planning_jobs 표가 없어, DB까지 되돌리면 옛 서버가 시작하지 못한다.
if [ "$mode" = databases ]; then echo 'DB까지 되돌렸습니다. 옛 서버는 이 DB에서 켜지지 않아 켜지 않았습니다'; exit 0; fi
if docker image inspect "$(old_image server)" > /dev/null 2>&1; then
  timed '6 옛 서버' old_compose up -d --no-deps --wait server
else
  echo '옛 서버 이미지가 없어 서버는 켜지 않았습니다'
fi
