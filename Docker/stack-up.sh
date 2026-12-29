#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/stack-common.sh"
build=false
gpu_mode=auto
for option in "$@"; do
  case "$option" in
    --build) build=true ;;
    --gpu) gpu_mode=required ;;
    --cpu) gpu_mode=disabled ;;
    *) echo 'Usage: bash Docker/stack-up.sh [--build] [--gpu|--cpu]' >&2; exit 1 ;;
  esac
done
base_compose=("${compose[@]}")
gpu_requested=false
if [ "$gpu_mode" = required ] || { [ "$gpu_mode" = auto ] && command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi -L >/dev/null 2>&1; }; then
  compose+=( -f "$compose_repo_dir/Docker/docker-compose.stack.gpu.yml" )
  gpu_requested=true
fi
if ! docker compose version >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo 'Start Docker Desktop (Linux containers) and check Docker Compose v2 is available.' >&2
  exit 1
fi
mkdir -p "$repo_dir/Docker/build" "$state_dir/init"
chmod 755 "$repo_dir/Docker/build" "$state_dir" "$state_dir/init"
cp "$repo_dir/Docker/init/01-schema.sql" "$state_dir/init/01-schema.sql"
# The base Compose mounts this file inside the read-only init directory.
# Precreate the target so Docker never has to write into that directory.
if [ -f "$repo_dir/Docker/migrations/20261013_add_planning_context.sql" ]; then
  cp "$repo_dir/Docker/migrations/20261013_add_planning_context.sql" "$state_dir/init/02-planning-context.sql"
fi
cp "$repo_dir/Docker/migrations/20261025_place_recommendation_messaging.sql" "$state_dir/init/03-place-recommendation-messaging.sql"
cp "$repo_dir/Docker/migrations/20261104_add_plan_character_emotion.sql" "$state_dir/init/04-plan-character-emotion.sql"
cp "$repo_dir/Docker/migrations/20261105_lili_dialogue_and_recommendation_jobs.sql" "$state_dir/init/05-lili-dialogue-and-recommendation-jobs.sql"
cp "$repo_dir/Docker/migrations/20261105c_planning_job_failure_dialogue.sql" "$state_dir/init/06-planning-job-failure-dialogue.sql"
cp "$repo_dir/Docker/migrations/20261226_place_districts_and_status.sql" "$state_dir/init/07-place-districts-and-status.sql"
cp "$repo_dir/Docker/migrations/20261226b_place_visit_conditions.sql" "$state_dir/init/08-place-visit-conditions.sql"
cp "$repo_dir/Docker/migrations/20261226c_place_corrections.sql" "$state_dir/init/09-place-corrections.sql"
cp "$repo_dir/Docker/migrations/20261227_place_closures.sql" "$state_dir/init/10-place-closures.sql"
cat > "$state_dir/init/02-local-user-column.sql" <<'SQL'
ALTER TABLE users ADD COLUMN IF NOT EXISTS provider_id VARCHAR(255);
SQL
chmod 644 "$state_dir/init/"*.sql

# A custom CA is optional. Ordinary machines use the bootstrap image's default
# Linux CA store, so Windows does not need /etc/ssl/certs or a host Python install.
export STACK_CUSTOM_CA=0
if [ -n "${SSL_CERT_FILE:-}" ]; then
  if [ ! -s "$SSL_CERT_FILE" ]; then
    echo 'SSL_CERT_FILE is set but does not point to a readable CA bundle. Fix or unset it.' >&2
    exit 1
  fi
  cp "$SSL_CERT_FILE" "$state_dir/ca-bundle.pem"
  export STACK_CUSTOM_CA=1
fi
if [ -s /etc/ssl/certs/java/cacerts ]; then
  cp /etc/ssl/certs/java/cacerts "$state_dir/java-cacerts"
else
  : > "$state_dir/java-cacerts"
fi

bootstrap=(docker run --rm --user "$(id -u):$(id -g)"
  --mount "type=bind,source=$STACK_STATE_DIR,target=/stack"
  --mount "type=bind,source=$compose_repo_dir/Docker/stack-bootstrap.py,target=/bootstrap.py,readonly"
  --env STACK_CUSTOM_CA --env HTTP_PROXY --env HTTPS_PROXY)
if [ -f "$repo_dir/.env" ]; then
  bootstrap+=(--mount "type=bind,source=$compose_repo_dir/.env,target=/stack/source.env,readonly")
fi
# Some cloud proxy names only resolve on the host. Carry the existing mapping
# into the helper and generated overlay without requiring host Python.
if command -v getent >/dev/null 2>&1; then
  for proxy_url in "${HTTPS_PROXY:-}" "${HTTP_PROXY:-}"; do
    [ -n "$proxy_url" ] || continue
    authority="${proxy_url#*://}"
    authority="${authority%%/*}"
    authority="${authority##*@}"
    proxy_host="${authority%%:*}"
    proxy_ip=$(getent ahostsv4 "$proxy_host" | awk 'NR == 1 {print $1}' || true)
    if [ -n "$proxy_ip" ]; then bootstrap+=(--add-host "$proxy_host:$proxy_ip"); fi
  done
fi
if [ "$(uname -s)" = Linux ] && [ -n "${HTTPS_PROXY:-}${HTTP_PROXY:-}" ]; then
  bootstrap+=(--env STACK_BUILD_NETWORK=host)
fi
"${bootstrap[@]}" python:3.12-slim-bookworm python /bootstrap.py
"${compose[@]}" config --quiet
if [ "$build" = true ]; then
  "${compose[@]}" build
else
  # Reuse installed images on normal startup; rebuild explicitly after source changes.
  missing=()
  for service in server embedding; do
    if ! docker image inspect "travelmate-$service:local" >/dev/null 2>&1; then
      missing+=("$service")
    fi
  done
  if [ "${#missing[@]}" -gt 0 ]; then "${compose[@]}" build "${missing[@]}"; fi
fi
if ! "${compose[@]}" up -d; then
  if [ "$gpu_mode" = auto ] && [ "$gpu_requested" = true ]; then
    echo 'Docker could not attach the detected GPU; restarting the stack with CPU inference.' >&2
    compose=("${base_compose[@]}")
    "${compose[@]}" up -d
  else
    exit 1
  fi
fi
# Apply the non-destructive local compatibility migration to retained volumes too.
db_ready=false
for attempt in {1..30}; do
  if "${compose[@]}" exec -T postgres pg_isready -U ssafy -d travel_db >/dev/null 2>&1; then
    "${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U ssafy -d travel_db -c 'ALTER TABLE users ADD COLUMN IF NOT EXISTS provider_id VARCHAR(255);'
    # 이미 적용한 DB에 다시 실행하면 뒤에 고친 변경 알림 함수가 옛것으로 돌아가고, 추천에서 뺀 장소까지 알림이 새로 쌓여 검색에 되살아난다.
    if [ -z "$("${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U ssafy -d travel_db -Atc "SELECT to_regclass('place_change_outbox')")" ]; then
      "${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U ssafy -d travel_db -f /docker-entrypoint-initdb.d/03-place-recommendation-messaging.sql
    fi
    "${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U ssafy -d travel_db -f /docker-entrypoint-initdb.d/06-planning-job-failure-dialogue.sql
    # 몸 상태를 말한 질문은 이 표가 없으면 실패한다. 이미 있으면 아무것도 바꾸지 않는다.
    "${compose[@]}" exec -T postgres psql -q -v ON_ERROR_STOP=1 -U ssafy -d travel_db < "$repo_dir/Docker/migrations/20261227c_place_accessibility.sql"
    db_ready=true
    break
  fi
  sleep 1
done
if [ "$db_ready" != true ]; then
  echo 'PostgreSQL did not become ready; inspect the postgres logs before retrying.' >&2
  exit 1
fi
"${compose[@]}" ps
echo 'Containers started. First BGE-M3 model download can take several minutes; use Docker/stack-status.sh to check readiness.'
