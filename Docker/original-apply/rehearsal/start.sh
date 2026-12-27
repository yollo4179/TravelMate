#!/usr/bin/env bash
# apply.sh가 만든 복사본 위에 새 검색 서버와 서버를 배포 설정으로 띄운다. LLM은 비용 한도를 지키는 프록시(release_check.py proxy)를 거친다.
# 실제 Kafka 대신 연습용 Kafka를 써서, 서버가 알림을 보내면 몇 건인지 셀 수 있게 한다.
# 사용법: REHEARSAL_DIR=... BACKUP_DIR=... APPLY_DATA_DIR=... bash start.sh
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
openai() { python -X utf8 -c "import json,sys; print(json.load(open(sys.argv[1], encoding='utf-8'))['EVAL_OPENAI_' + sys.argv[2]], end='')" "$REPO_DIR/.env.evaluation.json" "$1"; }
kakao() { grep -E "^$1=" "$repo_dir/Server/TravelMate/.env" | head -1 | cut -d= -f2- | tr -d '\r"'; }
export OPENAI_API_KEY="$(openai API_KEY)" OPENAI_MODEL="$(openai MODEL)" OPENAI_CONTEXT_TOKENS="${OPENAI_CONTEXT_TOKENS:-$(openai CONTEXT_TOKENS)}"
export OPENAI_MODEL_OUTPUT_LIMIT="$(openai MODEL_OUTPUT_LIMIT)" OPENAI_LIMITS_MODEL="$(openai LIMITS_MODEL)" OPENAI_LIMITS_SOURCE="$(openai LIMITS_SOURCE)"
export OPENAI_BASE_URL=${OPENAI_BASE_URL:-http://host.docker.internal:18080/v1} LLM_DAILY_COST_LIMIT_USD=0.5
export KAKAO_REST_API_KEY="$(kakao KAKAO_REST_API_KEY)" KAKAO_CLIENT_SECRET="$(kakao KAKAO_CLIENT_SECRET)"
export SEARCH_TRANSPORT=GRPC CONTEXTUAL_CANDIDATES=base-then-review CONTEXTUAL_REVIEW_MIN_SIMILARITY=0.54
# 질문 원문을 LangSmith로 보내지 않는다.
export LANGSMITH_API_KEY=
compose+=(-f "$REPO_DIR/Docker/original-apply/rehearsal/shared-models.compose.yml")
timed '7 새 검색 서버' "${compose[@]}" up -d --wait redis kafka model-relay embedding
timed '8 새 서버' "${compose[@]}" up -d --wait server
