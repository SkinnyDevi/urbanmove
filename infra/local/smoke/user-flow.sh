#!/usr/bin/env bash
# Prueba de humo de extremo a extremo del flujo de usuario (bloque A: identity + profiles + zones):
#   register -> login -> GET /auth/me -> espera GET /profiles/me -> PATCH /profiles/me (homeZoneId=tafira)
#   -> DELETE /profiles/me -> DELETE /auth/me -> login 401.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SMOKE_NAME="user-flow"
SMOKE_LOG_SERVICES="identity profiles"
# shellcheck source=infra/local/smoke/lib.sh
source "${SCRIPT_DIR}/lib.sh"
init_smoke_traps

IDENTITY_URL="${IDENTITY_URL:-http://localhost:8091}"
PROFILES_URL="${PROFILES_URL:-http://localhost:8092}"
HOME_ZONE="${HOME_ZONE:-tafira}"
POLL_TIMEOUT_SECONDS="${POLL_TIMEOUT_SECONDS:-30}"

echo "1/8 + 2/8 POST /auth/register y POST /auth/login"
register_and_login_user "$IDENTITY_URL" "smoke"
USER_ID="$SMOKE_USER_ID"
ACCESS_TOKEN="$SMOKE_ACCESS_TOKEN"
EMAIL="$SMOKE_EMAIL"
PASSWORD="$SMOKE_PASSWORD"
echo "    -> 201 Created + 200 OK (userId=${USER_ID}, email=${EMAIL})"

echo "3/8 GET /auth/me"
http_call GET "${IDENTITY_URL}/auth/me" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 200 "GET /auth/me"
ME_USER_ID="$(json_field userId)"
assert_eq "$ME_USER_ID" "$USER_ID" "GET /auth/me userId"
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
assert_eq "$PATCHED_ZONE" "$HOME_ZONE" "PATCH /profiles/me homeZoneId"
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
