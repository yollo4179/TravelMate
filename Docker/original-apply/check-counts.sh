#!/usr/bin/env bash
# 적용한 DB의 수가 자료를 만들 때 센 수와 하나라도 다르면 실패한다. 기대값은 자료 폴더의 expected-counts.txt에서 읽는다.
# 사용법: bash check-counts.sh <expected-counts.txt> <counts.sh에 줄 값 6개>
set -euo pipefail
expected=$1; shift
actual=$(bash "$(dirname "$0")/counts.sh" "$@")
if ! diff <(cat "$expected") <(echo "$actual") >&2; then
  echo '멈춤: 적용한 자료의 수가 기대한 값과 다릅니다 (< 기대, > 실제). 서버를 켜지 말고 rollback.sh databases로 되돌리세요' >&2
  exit 1
fi
echo "$actual"
