#!/usr/bin/env bash
# 앱이 판정하지 않는 11~30위도 앱과 같은 방법으로 판정한다. 앱과 DB는 바꾸지 않는다.
# 사용법: bash deeper.sh <결과 폴더> <질문 ID, 쉼표로 이음> <비용 상한 달러> <판정 저장 파일>
set -euo pipefail
export MSYS_NO_PATHCONV=1
root="$(cd "$(dirname "$0")/../../../.." && (pwd -W 2>/dev/null || pwd))"
mkdir -p "$1"; out="$(cd "$1" && (pwd -W 2>/dev/null || pwd))"
openai() { python -X utf8 -c "import json,sys; print(json.load(open(sys.argv[1], encoding='utf-8'))[sys.argv[2]], end='')" "$root/.env.evaluation.json" "EVAL_OPENAI_$1"; }
password="$(docker inspect travelmate-postgis-test --format '{{range .Config.Env}}{{println .}}{{end}}' | sed -n 's/^POSTGRES_PASSWORD=//p')"
search=deeper-search
cleanup() { [ -z "${proxy:-}" ] || kill "$proxy" 2>/dev/null || true; docker rm -f "$search" > /dev/null 2>&1 || true; }
trap cleanup EXIT
export DATABASE_URL_PREFIX="postgresql://travel_search:$password@host.docker.internal:15433/"
docker run -d --name "$search" --network docker_default -p 127.0.0.1:50061:50061 -e DATABASE_URL_PREFIX -e MODEL_SERVER_URL=http://travelmate-embedding:8000 \
  -e HF_HUB_OFFLINE=1 -e PYTHONDONTWRITEBYTECODE=1 -v docker_stack_models:/models:ro -v "$root:/repo:ro" -v "$out:/out" -w /repo --entrypoint python travelmate-embedding:local \
  Evaluation/tracks/search/review_comparison/serve.py Evaluation/tracks/search/review_comparison/reasons.json > /dev/null
python -I "$root/Evaluation/tracks/search/fixed_search/replay_proxy.py" "$root/Evaluation/datasets/experience-fixed-search-v1.0.0/queries.jsonl" "$out" "$3" "$4" > "$out/proxy.log" 2>&1 &
proxy=$!
until docker logs "$search" 2>&1 | grep -q READY; do
  [ "$(docker inspect -f '{{.State.Running}}' "$search")" = true ] || { docker logs "$search"; exit 1; }
  sleep 1
done
cd "$root/Server/TravelMate"
DEEPER_RUN_OUT="$out" DEEPER_RUN_IDS="$2" DEEPER_RUN_MODEL="$(openai MODEL)" OPENAI_API_KEY="$(openai API_KEY)" \
  PLACE_TEST_JDBC_URL="jdbc:postgresql://127.0.0.1:15433/travel_db_test?user=travel_search&password=$password" \
  ./gradlew test --offline --rerun --tests '*DeeperCandidatesRunTest' --console=plain | { grep -E "FAILED|BUILD|Exception|error:" || true; }
