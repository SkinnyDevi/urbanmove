#!/usr/bin/env bash
# Prueba de humo de extremo a extremo de la app del técnico (bloques A y B), con todas las peticiones a través de su nginx:
#   login del técnico sembrado (Bearer, rol maintenance) -> órdenes de mantenimiento y zonas con su token
#   -> contraseña incorrecta 401 -> cuenta user nueva: login correcto, pero órdenes 403.
# Necesita SEED_USERS_PASSWORD, la contraseña con la que identity sembró las cuentas demo: la toma del entorno o, si no
# está definida, de Docker Compose, que lee el .env. Nunca la muestra. Se puede repetir sobre el mismo entorno.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SMOKE_NAME="maintenance-app-flow"
# shellcheck disable=SC2034
SMOKE_LOG_SERVICES="maintenance-app identity maintenance zones"
# shellcheck source=infra/local/smoke/lib.sh
source "${SCRIPT_DIR}/lib.sh"
init_smoke_traps

APP_URL="${APP_URL:-http://localhost:8090}"
API_URL="${APP_URL}/api"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
TECHNICIAN_EMAIL="tech@urbanmove.com"
# La misma consulta que hace la bandeja de la app: órdenes activas, de 20 en 20.
ORDERS_PATH="/maintenance/maintenance-orders?status=PENDING%2CWITHDRAWN%2CCHARGING%2CREPAIRING%2CREADY_FOR_SERVICE&limit=20"

# Error de configuración, antes de la primera petición: no hay respuesta ni logs que mostrar.
abort() {
  echo "ERROR: $*" >&2
  exit 1
}

# Deja en TECHNICIAN_PASSWORD el valor del entorno, aunque esté vacío, o el que Compose le da a identity.
resolve_technician_password() {
  if [ -n "${SEED_USERS_PASSWORD+defined}" ]; then
    TECHNICIAN_PASSWORD="$SEED_USERS_PASSWORD"
    return
  fi
  command -v docker >/dev/null 2>&1 \
    || abort "SEED_USERS_PASSWORD is not in the environment and docker is not available to read it from .env"
  local environment
  # Los avisos y errores de Compose pueden citar trozos del .env, y con ellos la contraseña: no se muestran.
  if ! environment="$(cd "$REPO_ROOT" && docker compose config --environment 2>/dev/null)"; then
    abort "Docker Compose could not read SEED_USERS_PASSWORD: $(compose_failure_reason)"
  fi
  TECHNICIAN_PASSWORD="$(printf '%s\n' "$environment" | sed -n 's/^SEED_USERS_PASSWORD=//p')"
}

# Motivo del fallo de Compose: las variables obligatorias que faltan o, si es otro, cómo verlo.
compose_failure_reason() {
  local missing
  missing="$( (cd "$REPO_ROOT" && docker compose config --quiet 2>&1) \
    | grep -o 'required variable [A-Za-z0-9_]* is missing a value' | sort -u)" || true
  echo "${missing:-run 'docker compose config --quiet' in ${REPO_ROOT} to see why (its output may quote .env values)}"
}

# La contraseña va por el entorno y por la entrada estándar: como argumento se vería en la lista de procesos.
login_body() {
  LOGIN_EMAIL="$1" LOGIN_PASSWORD="$2" python3 -c '
import json, os
print(json.dumps({"email": os.environ["LOGIN_EMAIL"], "password": os.environ["LOGIN_PASSWORD"]}))'
}

login() {
  http_call POST "${API_URL}/identity/auth/login" \
    -H "Content-Type: application/json" \
    -H "X-Correlation-Id: $(uuid4)" \
    -d @- < <(login_body "$1" "$2")
}

# get_as <token> <ruta>
get_as() {
  http_call GET "${API_URL}$2" \
    -H "Authorization: Bearer $1" \
    -H "X-Correlation-Id: $(uuid4)"
}

assert_problem() {
  local status="$1" type="$2" label="$3"
  assert_status "$status" "$label"
  assert_eq "$(json_field type)" "/problems/${type}" "problem type of ${label}"
}

account_has_role() {
  python3 - "$BODY_FILE" "$1" <<'PY'
import json, sys
roles = json.load(open(sys.argv[1], encoding="utf-8"))["user"]["roles"]
sys.exit(0 if sys.argv[2] in roles else 1)
PY
}

# Falla si la respuesta no es una página JSON: nginx contesta 200 con la app a las rutas que no reenvía.
count_items() {
  python3 - "$BODY_FILE" <<'PY'
import json, sys
print(len(json.load(open(sys.argv[1], encoding="utf-8"))["items"]))
PY
}

resolve_technician_password
[ -n "$TECHNICIAN_PASSWORD" ] \
  || abort "SEED_USERS_PASSWORD is missing or empty: define it in the environment or in the .env file at the repository root, with the value identity was started with"

echo "1/4 POST /auth/login de ${TECHNICIAN_EMAIL}"
login "$TECHNICIAN_EMAIL" "$TECHNICIAN_PASSWORD"
assert_status 200 "POST /auth/login (${TECHNICIAN_EMAIL})"
assert_eq "$(json_field tokenType)" "Bearer" "tokenType"
account_has_role maintenance || fail "The account ${TECHNICIAN_EMAIL} does not have the maintenance role"
TECHNICIAN_TOKEN="$(json_field accessToken)"
[ -n "$TECHNICIAN_TOKEN" ] || fail "Empty accessToken in login response"
echo "    -> 200 OK (Bearer, rol maintenance)"

echo "2/4 GET /maintenance-orders y GET /zones con el token del técnico"
get_as "$TECHNICIAN_TOKEN" "$ORDERS_PATH"
assert_status 200 "GET /maintenance-orders"
ORDER_COUNT="$(count_items)"
get_as "$TECHNICIAN_TOKEN" "/zones/zones"
assert_status 200 "GET /zones"
ZONE_COUNT="$(count_items)"
[ "$ZONE_COUNT" -gt 0 ] || fail "GET /zones returned no seeded zones"
echo "    -> 200 OK (${ORDER_COUNT} órdenes activas en la página) y 200 OK (${ZONE_COUNT} zonas)"

echo "3/4 POST /auth/login con una contraseña incorrecta -> 401"
login "$TECHNICIAN_EMAIL" "WrongPass-$(uuid4)!"
assert_problem 401 invalid-credentials "POST /auth/login with a wrong password"
echo "    -> 401 invalid-credentials"

echo "4/4 Cuenta user nueva: login correcto y GET /maintenance-orders -> 403"
register_and_login_user "${API_URL}/identity" "maintenance-app-smoke"
get_as "$SMOKE_ACCESS_TOKEN" "$ORDERS_PATH"
assert_problem 403 forbidden "GET /maintenance-orders with the user role"
echo "    -> 201 + 200 OK (userId=${SMOKE_USER_ID}) y 403 forbidden"

echo "End-to-end maintenance app flow smoke test PASSED!"
