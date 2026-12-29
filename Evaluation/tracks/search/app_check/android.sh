#!/usr/bin/env bash
# 안드로이드 앱이 붙을 V3 서버를 시험 DB의 사본으로 띄운다. 원본 DB는 쓰지 않는다. Ctrl+C로 끈다.
# 사용법: bash Evaluation/tracks/search/app_check/android.sh
# 가입한 계정은 다음에도 남는다. 새 시험 자료로 다시 시작하려면 앞에 RESET_DB=1을 붙인다(가입한 계정도 지워진다).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../../.." && pwd)"
app_env="${ANDROID_ENV:-$root/Android/.env}"
server_port=8080
stop() { printf '%s\n' "$@" >&2; exit 1; }

for container in travelmate-postgis-test travelmate-embedding; do
  [ "$(docker inspect -f '{{.State.Running}}' "$container" 2>/dev/null)" = true ] \
    || stop "$container 컨테이너가 꺼져 있습니다. Docker Desktop을 켠 뒤 실행하세요: docker start $container"
done
# 평소 스택이 먼저 떠 있으면 휴대폰이 V3가 아닌 그 서버에 붙는다.
if netstat -ano | grep LISTENING | grep -qE ":$server_port[[:space:]]"; then
  stop "$server_port 포트를 다른 서버가 쓰고 있습니다. 그 서버를 끄고 다시 실행하세요."
fi

[ -f "$app_env" ] || stop "$app_env 파일이 없습니다."
server_url="${APP_SERVER_URL:-$(grep -E '^SERVER_URL=' "$app_env" | head -1 | cut -d= -f2- | tr -d '\r" ' || true)}"
app_host="$(printf '%s' "$server_url" | sed -E 's#^https?://([^:/]+).*#\1#')"
# 한국어 윈도우의 ipconfig는 UTF-8이 아니라서 바이트로 읽는다. 10.0.2.2는 에뮬레이터, localhost는 adb reverse로 붙을 때 쓴다.
addresses="$(ipconfig | LC_ALL=C grep -a IPv4 | LC_ALL=C grep -aoE '([0-9]{1,3}\.){3}[0-9]{1,3}' || true)"
printf '%s\n' "$addresses" 10.0.2.2 localhost | grep -qxF "$app_host" || stop \
  "앱의 SERVER_URL($server_url)이 이 PC의 주소가 아닙니다. 지금 PC의 주소:" "$addresses" \
  "$app_env의 SERVER_URL을 휴대폰과 같은 와이파이의 주소로 고치고 앱을 다시 빌드하세요."

if [ -n "${RESET_DB:-}" ]; then
  docker exec travelmate-postgis-test psql -U travel_search -d postgres -v ON_ERROR_STOP=1 -qc "drop database if exists travel_db_android with (force)"
fi
echo "휴대폰 앱이 붙을 주소: $server_url (추천 방식 V3)"
# V3는 장소 5곳의 글을 한 번에 보내 입력이 길다. 시험도 32768로 했다.
export CONVERSATION_DECISION=GROUPS_OF_5 OPENAI_CONTEXT_TOKENS=32768 APP_CHECK_DB=travel_db_android KEEP_DB=1
exec bash "$here/run.sh"
