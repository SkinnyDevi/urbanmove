#!/usr/bin/env bash
# Funciones comunes para los scripts de prueba de humo en infra/local/smoke/.

SMOKE_NAME="${SMOKE_NAME:-smoke}"
SMOKE_LOG_SERVICES="${SMOKE_LOG_SERVICES:-identity profiles reservations availability}"

BODY_FILE="$(mktemp)"
STATUS=""
DUMPED=0

cleanup() {
  rm -f "$BODY_FILE"
}

redact_body_file() {
  python3 - "$BODY_FILE" <<'PY'
import json, re, sys

raw = open(sys.argv[1], encoding="utf-8", errors="replace").read()
SENSITIVE_KEYS = {"accessToken", "refreshToken", "token", "password", "jwtSecret"}

def redact(obj):
    if isinstance(obj, dict):
        return {
            k: ("[REDACTED]" if k in SENSITIVE_KEYS else redact(v))
            for k, v in obj.items()
        }
    if isinstance(obj, list):
        return [redact(item) for item in obj]
    return obj

try:
    parsed = json.loads(raw)
    print(json.dumps(redact(parsed), ensure_ascii=False))
except Exception:
    if any(k in raw for k in SENSITIVE_KEYS):
        print(re.sub(r'("(?:accessToken|refreshToken|token|password|jwtSecret)"\s*:\s*)"[^"]*"', r'\1"[REDACTED]"', raw))
    else:
        print(raw)
PY
}

dump_diagnostics() {
  if [ "$DUMPED" -ne 0 ]; then
    return 0
  fi
  DUMPED=1
  if [ -s "$BODY_FILE" ]; then
    echo "Last response body (sensitive fields redacted):" >&2
    redact_body_file >&2 || echo "[unable to print redacted body]" >&2
    echo >&2
  fi
  if command -v docker >/dev/null 2>&1; then
    echo "--- docker compose logs ${SMOKE_LOG_SERVICES} localstack (tail 80) ---" >&2
    # shellcheck disable=SC2086
    docker compose logs --tail=80 ${SMOKE_LOG_SERVICES} localstack >&2 || true
    echo "--- localstack:/tmp/activate-reservation-expiration.log ---" >&2
    docker compose exec -T localstack bash -c \
      'if [ -f /tmp/activate-reservation-expiration.log ]; then cat /tmp/activate-reservation-expiration.log; else echo "(not found)"; fi' \
      >&2 || true
  fi
}

fail() {
  echo "ERROR: $*" >&2
  dump_diagnostics
  exit 1
}

on_error() {
  local exit_code=$?
  echo "ERROR: ${SMOKE_NAME} smoke test failed (exit=${exit_code}, last HTTP status=${STATUS:-n/a})" >&2
  dump_diagnostics
  exit "$exit_code"
}

init_smoke_traps() {
  trap cleanup EXIT
  trap on_error ERR
}

uuid4() {
  python3 -c 'import uuid; print(uuid.uuid4())'
}

json_field() {
  local field="$1"
  python3 - "$BODY_FILE" "$field" <<'PY'
import json, sys
data = json.load(open(sys.argv[1], encoding="utf-8"))
val = data
for part in sys.argv[2].split("."):
    val = val[part]
if isinstance(val, bool):
    print("true" if val else "false")
elif val is None:
    print("")
else:
    print(val)
PY
}

http_call() {
  local method="$1"
  local url="$2"
  shift 2
  STATUS=""
  : > "$BODY_FILE"
  STATUS="$(curl -sS --max-time 10 -o "$BODY_FILE" -w '%{http_code}' -X "$method" "$url" "$@")"
}

assert_status() {
  local expected="$1"
  local label="$2"
  if [ "$STATUS" != "$expected" ]; then
    fail "Expected HTTP ${expected} for ${label}, got ${STATUS:-<none>}"
  fi
}

assert_eq() {
  local actual="$1"
  local expected="$2"
  local label="$3"
  if [ "$actual" != "$expected" ]; then
    fail "Expected ${label}='${expected}', got '${actual}'"
  fi
}

register_and_login_user() {
  local identity_url="$1"
  local prefix="${2:-smoke}"

  local run_id
  run_id="$(uuid4)"
  SMOKE_EMAIL="${prefix}-${run_id}@urbanmove.com"
  SMOKE_PASSWORD="SmokePass-${run_id}!"
  SMOKE_FULL_NAME="Smoke User"

  http_call POST "${identity_url}/auth/register" \
    -H "Content-Type: application/json" \
    -H "Idempotency-Key: $(uuid4)" \
    -H "X-Correlation-Id: $(uuid4)" \
    -d "{\"email\":\"${SMOKE_EMAIL}\",\"password\":\"${SMOKE_PASSWORD}\",\"fullName\":\"${SMOKE_FULL_NAME}\"}"
  assert_status 201 "POST /auth/register"
  # Variable de salida consumida por los scripts que cargan lib.sh (user-flow.sh, reservation-flow.sh).
  # shellcheck disable=SC2034
  SMOKE_USER_ID="$(json_field userId)"

  http_call POST "${identity_url}/auth/login" \
    -H "Content-Type: application/json" \
    -H "X-Correlation-Id: $(uuid4)" \
    -d "{\"email\":\"${SMOKE_EMAIL}\",\"password\":\"${SMOKE_PASSWORD}\"}"
  assert_status 200 "POST /auth/login"
  SMOKE_ACCESS_TOKEN="$(json_field accessToken)"
  if [ -z "$SMOKE_ACCESS_TOKEN" ]; then
    fail "Empty accessToken in login response"
  fi
}
