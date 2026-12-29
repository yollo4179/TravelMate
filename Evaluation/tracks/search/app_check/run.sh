#!/usr/bin/env bash
# 시험 DB의 일회용 사본으로 앱 전체를 띄워 브라우저에서 추천 대화를 직접 써 본다. Ctrl+C를 누르면 이 스크립트가 띄운 것과 사본만 없앤다.
# 사용법: bash Evaluation/tracks/search/app_check/run.sh   → http://localhost:5173
# 필요한 것: travelmate-postgis-test(시험 DB)와 travelmate-embedding(모델 서버) 컨테이너, Server/TravelMate/.env, .env.evaluation.json
# 질문 하나에 LLM을 3~4번 유료로 부른다(약 $0.01).
set -euo pipefail
export MSYS_NO_PATHCONV=1
root="$(cd "$(dirname "$0")/../../../.." && (pwd -W 2>/dev/null || pwd))"
out="${APP_CHECK_OUT:-$root/Server/TravelMate/build/app-check}"; mkdir -p "$out"
# 다른 시험 DB로 띄울 때 SEARCH_CONFIG에 설정 파일을 준다.
search_config="${SEARCH_CONFIG:-Evaluation/tracks/search/review_comparison/reasons.json}"
search=app-check-search; redis=app-check-redis; db_port="${DB_PORT:-15433}"
# 시험 계정과 대화 기록이 시험 DB에 쌓이지 않게 앱은 사본에만 쓴다.
db_copy="${APP_CHECK_DB:-travel_db_app_check}"
db_admin() { docker exec travelmate-postgis-test psql -U travel_search -d postgres -v ON_ERROR_STOP=1 -qc "$1"; }
db_exists() { [ "$(docker exec travelmate-postgis-test psql -U travel_search -d postgres -Atqc "select 1 from pg_database where datname = '$db_copy'")" = 1 ]; }

setting() { grep -E "^$1=" "$root/Server/TravelMate/.env" | head -1 | cut -d= -f2- | tr -d '\r"'; }
openai() { python -X utf8 -c "import json,sys; print(json.load(open(sys.argv[1], encoding='utf-8'))[sys.argv[2]], end='')" "$root/.env.evaluation.json" "EVAL_OPENAI_$1"; }
cleanup() {
  [ -z "${web_pid:-}" ] || kill "$web_pid" 2>/dev/null || true
  docker logs "$search" > "$out/search.log" 2>&1 || true
  docker rm -f "$search" "$redis" > /dev/null 2>&1 || true
  # 휴대폰 앱은 가입한 계정을 계속 쓰므로 KEEP_DB를 주면 사본을 남긴다.
  [ -n "${KEEP_DB:-}" ] || db_admin "drop database if exists $db_copy with (force)" || true
}
trap cleanup EXIT

DB_PASSWORD="$(docker inspect travelmate-postgis-test --format '{{range .Config.Env}}{{println .}}{{end}}' | sed -n 's/^POSTGRES_PASSWORD=//p')"
export DB_PASSWORD DB_USERNAME=travel_search DB_URL="jdbc:postgresql://127.0.0.1:$db_port/$db_copy"
if [ -z "${KEEP_DB:-}" ] || ! db_exists; then
  db_admin "drop database if exists $db_copy with (force)"
  db_admin "create database $db_copy template travel_db_test"
fi
export DATABASE_URL_PREFIX="postgresql://$DB_USERNAME:$DB_PASSWORD@host.docker.internal:$db_port/"
docker rm -f "$search" "$redis" > /dev/null 2>&1 || true
docker run -d --name "$redis" -p 127.0.0.1:16379:6379 redis:7-alpine --save "" > /dev/null
# host.docker.internal을 거치면 같은 출발 포트를 다시 쓴 연결이 1분 넘게 멈춘다. 모델 서버와 같은 네트워크에서 직접 부른다.
model_network="$(docker inspect travelmate-embedding --format '{{range $name, $_ := .NetworkSettings.Networks}}{{println $name}}{{end}}' | head -1)"
docker run -d --name "$search" --network "$model_network" -p 127.0.0.1:50061:50061 -e DATABASE_URL_PREFIX -e MODEL_SERVER_URL=http://travelmate-embedding:8000 \
  -e HF_HUB_OFFLINE=1 -e PYTHONDONTWRITEBYTECODE=1 -v docker_stack_models:/models:ro -v "$root:/repo:ro" -v "$out:/out" \
  -w /repo --entrypoint python travelmate-embedding:local \
  Evaluation/tracks/search/review_comparison/serve.py "$search_config" > /dev/null
until docker logs "$search" 2>&1 | grep -q READY; do
  [ "$(docker inspect -f '{{.State.Running}}' "$search")" = true ] || { docker logs "$search"; exit 1; }
  sleep 2
done

(cd "$root/Client/travel-mate-frontend" && exec node node_modules/vite/bin/vite.js --port 5173 --strictPort) > "$out/web.log" 2>&1 &
web_pid=$!
sleep 3; kill -0 "$web_pid" 2>/dev/null || { echo "웹을 띄우지 못했습니다. 5173 포트를 이미 쓰고 있는지 확인하세요: $out/web.log"; exit 1; }

# 시험 DB에 쌓인 변경 기록이 실제 Kafka로 나가지 않게 닫힌 포트로 돌린다. 현재 위치 검색은 GRPC에서만 된다.
export KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:1 SEARCH_TRANSPORT=GRPC SEARCH_GRPC_TARGET=127.0.0.1:50061
export REDIS_HOST=127.0.0.1 REDIS_PORT=16379 REDIS_PASSWORD= REDIS_SSL_ENABLED=false
export JWT_SECRET="$(setting JWT_SECRET)" KAKAO_REST_API_KEY="$(setting KAKAO_REST_API_KEY)" KAKAO_CLIENT_SECRET="$(setting KAKAO_CLIENT_SECRET)"
export LLM_PROVIDER=OPENAI OPENAI_API_KEY="$(openai API_KEY)" OPENAI_BASE_URL="${OPENAI_BASE_URL:-https://api.openai.com/v1}"
export OPENAI_MODEL="$(openai MODEL)" OPENAI_CONTEXT_TOKENS="${OPENAI_CONTEXT_TOKENS:-$(openai CONTEXT_TOKENS)}" OPENAI_MODEL_OUTPUT_LIMIT="$(openai MODEL_OUTPUT_LIMIT)"
export OPENAI_LIMITS_MODEL="$(openai LIMITS_MODEL)" OPENAI_LIMITS_SOURCE="$(openai LIMITS_SOURCE)"
export EXECUTION_OBSERVATION_DIRECTORY="$out/observations"
# 추천을 정하는 방법은 V3다. 이전 방식(D)으로 띄우려면 CONVERSATION_DECISION=STAGED를 앞에 붙인다.
export CONVERSATION_DECISION="${CONVERSATION_DECISION:-GROUPS_OF_5}"
echo "준비되면 http://localhost:5173 을 여세요. 서버 로그: $out/server.log, 검색 단계별 시간: $out/stage-times.jsonl, 검색 로그(끌 때 저장): $out/search.log"
cd "$root/Server/TravelMate" && ./gradlew bootRun --offline --console=plain ${GRADLE_ARGS:-} > "$out/server.log" 2>&1
