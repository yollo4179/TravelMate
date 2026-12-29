#!/usr/bin/env bash
# 장소 DB에 아직 없는 표와 열을 순서대로 만든다. 모두 다시 실행해도 되지만, 장소 자료를 넣은 뒤에는 20261025를 다시 실행하지 않는다
# (변경 알림 함수가 옛것으로 돌아가고 모든 장소의 알림이 새로 쌓인다).
# 사용법: bash migrate-places.sh <컨테이너> <사용자> <DB>
set -euo pipefail
migrations=$(cd "$(dirname "$0")/../migrations" && pwd)
for name in 20261013_add_planning_context 20261013_add_user_provider_id 20261025_place_recommendation_messaging \
            20261105_lili_dialogue_and_recommendation_jobs 20261105c_planning_job_failure_dialogue \
            20261226_place_districts_and_status 20261226b_place_visit_conditions 20261226c_place_corrections 20261227_place_closures 20261227b_tour_api_raw \
            20261227c_place_accessibility; do
  docker exec -i "$1" psql -q -v ON_ERROR_STOP=1 -U "$2" -d "$3" < "$migrations/$name.sql"
  echo "적용: $name"
done
