#!/usr/bin/env bash
# 비교 한쪽을 돌린다. 사용법: run.sh <결과 폴더> <off|on> <NEAREST|ALL> <비용 한도($)>
# 앱은 시험 DB의 일회용 사본에 쓰고, 끝나면 이 스크립트가 띄운 것만 끈다.
set -uo pipefail
root="$(cd "$(dirname "$0")/../../../.." && (pwd -W 2>/dev/null || pwd))"; cd "$root"
run="$1"; out="$run/$2"; fixed=Evaluation/tracks/search/fixed_search; mkdir -p "$out/app"
if netstat -ano | grep LISTENING | grep -qE ":(8080|18080|5173) "; then echo "포트 사용 중"; exit 1; fi
python -I $fixed/replay_proxy.py "$run/queries.jsonl" "$out" "$4" "$run/answers.jsonl" > "$out/proxy.log" 2>&1 & proxy=$!
# 비용은 프록시가 막는다. 다시 쓰는 답의 토큰까지 더하는 앱의 하루 한도는 비교에서만 넉넉히 둔다.
CONVERSATION_JUDGMENT_REVIEWS="$3" OPENAI_CONTEXT_TOKENS=32768 LLM_DAILY_COST_LIMIT_USD=20 OPENAI_BASE_URL=http://127.0.0.1:18080/v1 \
  APP_CHECK_OUT="$root/$out/app" bash Evaluation/tracks/search/app_check/run.sh > "$out/run-sh.log" 2>&1 & app=$!
for _ in $(seq 90); do curl -s -o /dev/null http://localhost:8080/ && break; kill -0 $app 2>/dev/null || break; sleep 2; done
APP_USER=rd$(date +%s); APP_PASSWORD="$(python -c "import secrets; print(secrets.token_urlsafe(16)+'aA1!')")"; export APP_USER APP_PASSWORD
python -X utf8 -c "
import json, os, urllib.request
user = os.environ['APP_USER']
body = {'userId': user, 'email': user + '@example.com', 'password': os.environ['APP_PASSWORD'], 'nickname': user}
urllib.request.urlopen(urllib.request.Request('http://localhost:8080/api/users/signup', json.dumps(body).encode(), {'Content-Type': 'application/json'}))"
python -X utf8 $fixed/ask.py "$run/queries.jsonl" "$out/results.jsonl" > "$out/run.txt" 2>&1; echo "질문 끝: $?"
server=$(netstat -ano | grep LISTENING | grep -E ":8080 " | awk '{print $5}' | head -1); [ -n "$server" ] && taskkill //PID "$server" //F > /dev/null
wait $app; kill $proxy 2>/dev/null
tail -1 "$out/llm-cost.jsonl"; wc -l < "$out/results.jsonl"
