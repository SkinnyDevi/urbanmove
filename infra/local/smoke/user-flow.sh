#!/usr/bin/env bash
# Prueba de humo de extremo a extremo del flujo de usuario (bloque A: identity + profiles + zones):
#   register -> login -> GET /auth/me -> espera GET /profiles/me -> PATCH /profiles/me (homeZoneId=tafira)
#   -> DELETE /profiles/me -> DELETE /auth/me -> login 401.
set -Eeuo pipefail

IDENTITY_URL="${IDENTITY_URL:-http://localhost:8091}"
PROFILES_URL="${PROFILES_URL:-http://localhost:8092}"
HOME_ZONE="${HOME_ZONE:-tafira}"
POLL_TIMEOUT_SECONDS="${POLL_TIMEOUT_SECONDS:-30}"

BODY_FILE="$(mktemp)"
STATUS=""
DUMPED=0

cleanup() {
  rm -f "$BODY_FILE"
}

dump_diagnostics() {
  if [ "$DUMPED" -ne 0 ]; then
    return 0
  fi
  DUMPED=1
  if [ -s "$BODY_FILE" ]; then
    echo "Last response body:" >&2
    cat "$BODY_FILE" >&2
    echo >&2
  fi
  if command -v docker >/dev/null 2>&1; then
    echo "--- docker compose logs identity profiles (tail 80) ---" >&2
    docker compose logs --tail=80 identity profiles >&2 || true
  fi
}

fail() {
  echo "ERROR: $*" >&2
  dump_diagnostics
  exit 1
}

on_error() {
  local exit_code=$?
  echo "ERROR: user-flow smoke test failed (exit=${exit_code}, last HTTP status=${STATUS:-n/a})" >&2
  dump_diagnostics
  exit "$exit_code"
}

trap cleanup EXIT
trap on_error ERR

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
print("" if val is None else val)
PY
}

http_call() {
  local method="$1"
  local url="$2"
  shift 2
  STATUS="$(curl -sS --max-time 10 -o "$BODY_FILE" -w '%{http_code}' -X "$method" "$url" "$@")"
}

assert_status() {
  local expected="$1"
  local label="$2"
  if [ "$STATUS" != "$expected" ]; then
    fail "Expected HTTP ${expected} for ${label}, got ${STATUS}"
  fi
}

RUN_ID="$(uuid4)"
EMAIL="smoke-${RUN_ID}@urbanmove.com"
PASSWORD="SmokePass-${RUN_ID}!"
FULL_NAME="Smoke User"
CORR_ID="$(uuid4)"
IDEM_KEY="$(uuid4)"

echo "1/8 POST /auth/register (${EMAIL})"
http_call POST "${IDENTITY_URL}/auth/register" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: ${IDEM_KEY}" \
  -H "X-Correlation-Id: ${CORR_ID}" \
  -d "{\"email\":\"${EMAIL}\",\"password\":\"${PASSWORD}\",\"fullName\":\"${FULL_NAME}\"}"
assert_status 201 "POST /auth/register"
USER_ID="$(json_field userId)"
echo "    -> 201 Created (userId=${USER_ID})"

echo "2/8 POST /auth/login"
http_call POST "${IDENTITY_URL}/auth/login" \
  -H "Content-Type: application/json" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"email\":\"${EMAIL}\",\"password\":\"${PASSWORD}\"}"
assert_status 200 "POST /auth/login"
ACCESS_TOKEN="$(json_field accessToken)"
if [ -z "$ACCESS_TOKEN" ]; then
  fail "Empty accessToken in login response"
fi
echo "    -> 200 OK (JWT issued)"

echo "3/8 GET /auth/me"
http_call GET "${IDENTITY_URL}/auth/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 200 "GET /auth/me"
ME_USER_ID="$(json_field userId)"
if [ "$ME_USER_ID" != "$USER_ID" ]; then
  fail "GET /auth/me returned userId=${ME_USER_ID}, expected ${USER_ID}"
fi
echo "    -> 200 OK (userId=${ME_USER_ID})"

echo "4/8 Polling GET /profiles/me until UserRegistered is projected (timeout=${POLL_TIMEOUT_SECONDS}s)"
DEADLINE=$(( $(date +%s) + POLL_TIMEOUT_SECONDS ))
PROFILE_READY=0
while [ "$(date +%s)" -le "$DEADLINE" ]; do
  http_call GET "${PROFILES_URL}/profiles/me" \
    -H "Authorization: Bearer ${ACCESS_TOKEN}" \
    -H "X-Correlation-Id: $(uuid4)"
  if [ "$STATUS" = "200" ]; then
    PROFILE_READY=1
    break
  fi
  if [ "$STATUS" != "404" ]; then
    fail "Unexpected HTTP ${STATUS} while polling GET /profiles/me"
  fi
  sleep 1
done
if [ "$PROFILE_READY" -ne 1 ]; then
  fail "Timed out waiting for profile projection from UserRegistered"
fi
VERSION="$(json_field version)"
echo "    -> 200 OK (version=${VERSION})"

echo "5/8 PATCH /profiles/me (homeZoneId=${HOME_ZONE})"
http_call PATCH "${PROFILES_URL}/profiles/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"version\":${VERSION},\"phone\":\"+34 612 345 678\",\"preferredVehicleType\":\"SCOOTER\",\"homeZoneId\":\"${HOME_ZONE}\",\"notificationsEnabled\":true}"
assert_status 200 "PATCH /profiles/me"
PATCHED_ZONE="$(json_field homeZoneId)"
PATCHED_VERSION="$(json_field version)"
if [ "$PATCHED_ZONE" != "$HOME_ZONE" ]; then
  fail "Expected homeZoneId=${HOME_ZONE}, got ${PATCHED_ZONE}"
fi
echo "    -> 200 OK (homeZoneId=${PATCHED_ZONE}, version=${PATCHED_VERSION})"

echo "6/8 DELETE /profiles/me (step 1 of soft delete)"
http_call DELETE "${PROFILES_URL}/profiles/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 204 "DELETE /profiles/me"
http_call GET "${PROFILES_URL}/profiles/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 404 "GET /profiles/me after delete"
echo "    -> 204 No Content (GET /profiles/me now 404)"

echo "7/8 DELETE /auth/me (step 2 of soft delete)"
http_call DELETE "${IDENTITY_URL}/auth/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 204 "DELETE /auth/me"
http_call GET "${IDENTITY_URL}/auth/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 401 "GET /auth/me after delete"
echo "    -> 204 No Content (GET /auth/me now 401)"

echo "8/8 POST /auth/login after soft delete -> 401"
http_call POST "${IDENTITY_URL}/auth/login" \
  -H "Content-Type: application/json" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"email\":\"${EMAIL}\",\"password\":\"${PASSWORD}\"}"
assert_status 401 "POST /auth/login after delete"
echo "    -> 401 Invalid credentials"

echo "End-to-end user flow smoke test PASSED!"
