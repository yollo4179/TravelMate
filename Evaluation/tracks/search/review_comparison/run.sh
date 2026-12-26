#!/usr/bin/env bash
# 설정 파일의 방식마다 검색 결과를 만들고 코드로 검사한다. 유료 호출은 없다.
# 사용법: DB_PASSWORD=... bash Evaluation/tracks/search/review_comparison/run.sh <development|final|reasons> <결과 폴더>
# reasons는 채택한 방식의 상위 5곳으로 추천을 만든다. REASON_RUN_QUESTIONS=DEVELOPMENT|EVALUATION을 준다.
# OPENAI_API_KEY와 REASON_RUN_MODEL을 주면 유료로 부르고, 없으면 상위 5곳만 만든다. REASON_RUN_IDS=C1,L1처럼 일부만 돌릴 수 있다.
set -euo pipefail
export MSYS_NO_PATHCONV=1
root="$(cd "$(dirname "$0")/../../../.." && (pwd -W 2>/dev/null || pwd))"
mode="$1"; test_class=ReviewComparisonRunTest; [ "$mode" != reasons ] || test_class=RecommendationReasonRunTest
mkdir -p "$2"; out="$(cd "$2" && (pwd -W 2>/dev/null || pwd))"
db_port="${DB_PORT:-15433}"; db_user="${DB_USER:-travel_search}"
export DATABASE_URL_PREFIX="postgresql://$db_user:$DB_PASSWORD@host.docker.internal:$db_port/"
export MODEL_SERVER_URL="${MODEL_SERVER_URL:-http://host.docker.internal:8000}"
tool=(docker run --rm -e DATABASE_URL_PREFIX -e MODEL_SERVER_URL
      -e HF_HUB_OFFLINE=1 -e PYTHONDONTWRITEBYTECODE=1 -v docker_stack_models:/models:ro -v "$root:/repo:ro" -v "$out:/out"
      -w /repo --entrypoint python)
image="${SEARCH_IMAGE:-travelmate-embedding:local}"; here=Evaluation/tracks/search/review_comparison
"${tool[@]}" -d --name review-comparison-search -p 127.0.0.1:50061-50065:50061-50065 "$image" "$here/serve.py" "$here/$mode.json" > /dev/null
trap 'docker rm -f review-comparison-search > /dev/null' EXIT
until docker logs review-comparison-search 2>&1 | grep -q READY; do
  [ "$(docker inspect -f '{{.State.Running}}' review-comparison-search)" = true ] || { docker logs review-comparison-search; exit 1; }
  sleep 2
done
(cd "$root/Server/TravelMate" && REVIEW_COMPARISON_OUT="$out" REASON_RUN_OUT="$out" REASON_RUN_PORT=50061 REVIEW_COMPARISON_CONFIG="$root/$here/$mode.json" \
  PLACE_TEST_JDBC_URL="jdbc:postgresql://127.0.0.1:$db_port/travel_db_test?user=$db_user&password=$DB_PASSWORD" \
  ./gradlew test --offline --rerun ${GRADLE_ARGS:-} --tests "*$test_class" --console=plain | { grep -E "FAILED|BUILD|Exception" || true; })
[ "$mode" = reasons ] || "${tool[@]}" "$image" "$here/check_$mode.py" /out
