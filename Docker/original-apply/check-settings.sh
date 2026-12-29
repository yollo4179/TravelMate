#!/usr/bin/env bash
# 적용하기 전에 정한 설정이 들어 있는지 본다. 값은 화면에 쓰지 않고 이름만 쓴다.
# 사용법: bash check-settings.sh <runtime.env> <저장소의 .env>
set -euo pipefail
runtime=$1 source_env=$2
# compose처럼 같은 이름이 여러 번 있으면 마지막 값을 쓴다.
value() { { grep -E "^$2=" "$1" || true; } | tail -1 | cut -d= -f2- | tr -d "\r\"'"; }
wrong=()
expect() { [ "$(value "$1" "$2")" = "$3" ] || wrong+=("$2: $4"); }
for name in JWT_SECRET FASTAPI_DB_PASSWORD OPENAI_API_KEY OPENAI_MODEL OPENAI_MODEL_OUTPUT_LIMIT OPENAI_LIMITS_MODEL OPENAI_LIMITS_SOURCE \
            KAKAO_REST_API_KEY KAKAO_CLIENT_SECRET; do
  [ -n "$(value "$runtime" "$name")" ] || wrong+=("$name: 비어 있음")
done
while IFS='=' read -r name wanted; do
  expect "$runtime" "$name" "$wanted" "정한 값은 '$wanted'"
done < <(grep -E '^[A-Z]' "$(dirname "$0")/settings.env" | tr -d '\r')
# stack-up.sh가 켤 때마다 이 값으로 runtime.env의 LANGSMITH_API_KEY를 다시 채운다.
if [ -f "$source_env" ]; then expect "$source_env" LANGCHAIN_API_KEY '' '비어 있어야 함(.env)'; fi
[ ${#wrong[@]} -eq 0 ] || { printf '%s\n' "${wrong[@]}" >&2; exit 1; }
