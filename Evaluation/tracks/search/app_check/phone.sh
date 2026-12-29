#!/usr/bin/env bash
# USB로 연결한 휴대폰에 앱을 설치하고, 그 앱이 붙을 V3 서버를 띄운다. Ctrl+C로 서버를 끈다.
# 사용법: bash Evaluation/tracks/search/app_check/phone.sh
# 휴대폰의 8080을 USB 케이블로 PC의 8080에 바로 잇는다. 와이파이나 테더링의 주소가 바뀌어도 앱을 다시 만들지 않는다.
# 케이블을 뽑았다 꽂으면 이 연결이 끊긴다. 그때는 서버를 끄고 다시 실행한다.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../../.." && pwd)"
android="${ANDROID_DIR:-$root/.claude/worktrees/android/Android}"
app_id=com.ssafy.travelmate
stop() { printf '%s\n' "$@" >&2; exit 1; }

sdk="$(sed -n 's/^sdk\.dir=//p' "$android/local.properties" 2>/dev/null | tr -d '\r' | sed 's#\\\\#/#g; s#\\:#:#g')"
adb="${ADB:-$sdk/platform-tools/adb.exe}"
[ -x "$adb" ] || stop "adb를 찾지 못했습니다: $adb"
# 시뮬레이터가 함께 켜져 있어도 휴대폰만 고른다.
phones="$("$adb" devices | tr -d '\r' | awk '$2 != "" && $1 !~ /^emulator-/ && NR > 1')"
if printf '%s\n' "$phones" | grep -q unauthorized; then stop "휴대폰에 뜬 'USB 디버깅을 허용하시겠습니까?'에서 허용을 누르고 다시 실행하세요."; fi
serials="$(printf '%s\n' "$phones" | awk '$2 == "device" { print $1 }')"
[ -n "$serials" ] || stop "휴대폰을 찾지 못했습니다. 케이블과 휴대폰 설정의 개발자 옵션 > USB 디버깅을 확인하세요."
[ "$(printf '%s\n' "$serials" | wc -l)" -eq 1 ] || [ -n "${PHONE:-}" ] || stop "휴대폰이 여러 대입니다. 앞에 PHONE=<번호>를 붙이세요:" "$serials"
phone="${PHONE:-$serials}"

export APP_SERVER_URL=http://localhost:8080/
echo "앱을 만드는 중입니다 ($phone)"
(
  cd "$android"
  # 안드로이드 빌드는 Android Studio에 든 JDK로 한다. 서버가 쓰는 JDK는 바꾸지 않는다.
  for jdk in "/c/Program Files/Android/Android Studio1/jbr" "/c/Program Files/Android/Android Studio/jbr"; do
    if [ -d "$jdk" ]; then export JAVA_HOME="$jdk"; break; fi
  done
  ./gradlew :app:assembleDebug --console=plain -q "-PserverUrl=$APP_SERVER_URL"
  # 경로를 상대로 주어 Git Bash가 바꾸지 않게 한다. 깔린 앱의 자료는 지우지 않는다.
  "$adb" -s "$phone" install -r app/build/outputs/apk/debug/app-debug.apk \
    || stop "설치하지 못했습니다. 다른 PC에서 만든 같은 앱이 깔려 있으면 휴대폰에서 지운 뒤 다시 실행하세요(앱에 저장된 로그인은 사라집니다)."
)
"$adb" -s "$phone" reverse tcp:8080 tcp:8080 > /dev/null
"$adb" -s "$phone" shell monkey -p "$app_id" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1 || true
# 앱만 다시 설치할 때 켜져 있는 V3 서버를 끄지 않는다.
if netstat -ano | grep LISTENING | grep -qE ":8080[[:space:]]" \
  && [ "$(docker inspect -f '{{.State.Running}}' app-check-search 2>/dev/null)" = true ]; then
  echo "앱을 설치하고 열었습니다. V3 서버는 이미 켜져 있어 그대로 씁니다."
  exit 0
fi
echo "앱을 설치하고 열었습니다. 서버가 켜질 때까지 1~2분 기다린 뒤 로그인하세요."
exec bash "$here/android.sh"
