#!/usr/bin/env bash
# Prueba de humo de extremo a extremo de las incidencias y su relé a maintenance
# (bloque A: identity + availability + incidents; bloque B: maintenance):
#   register + login -> 3 vehículos AVAILABLE sin orden activa -> BREAKDOWN en V1 (201, repetición 200)
#   -> el relé abre la orden en maintenance -> 2ª incidencia de V1 enlazada a la misma orden
#   -> MISSING_VEHICLE en V2 sin orden -> el técnico resuelve la 1ª y la orden sigue abierta
#   -> con maintenance parado, V3 se reporta igual y se enlaza solo cuando maintenance vuelve
#   -> cancelar las órdenes creadas.
# Se ejecuta desde la raíz del repo, porque para y arranca maintenance con docker compose.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SMOKE_NAME="incident-flow"
SMOKE_LOG_SERVICES="identity availability maintenance incidents"
# shellcheck source=infra/local/smoke/lib.sh
source "${SCRIPT_DIR}/lib.sh"
init_smoke_traps

IDENTITY_URL="${IDENTITY_URL:-http://localhost:8091}"
AVAILABILITY_URL="${AVAILABILITY_URL:-http://localhost:8082}"
MAINTENANCE_URL="${MAINTENANCE_URL:-http://localhost:8084}"
INCIDENTS_URL="${INCIDENTS_URL:-http://localhost:8095}"
# Un barrido (5 s) y, si el primer intento falla, la espera máxima hasta el segundo (30 s).
RELAY_TIMEOUT_SECONDS="${RELAY_TIMEOUT_SECONDS:-60}"
# Suma de las esperas máximas entre los 5 intentos (30 + 60 + 120 + 240 s) más los barridos y las llamadas.
# Lo normal es que baste con el segundo o el tercero; el sondeo termina en cuanto el relé cambia de estado.
RECOVERY_TIMEOUT_SECONDS="${RECOVERY_TIMEOUT_SECONDS:-490}"
# Tiempo que se vigila que MISSING_VEHICLE no abra ninguna orden: más de dos barridos de 5 s.
NO_ORDER_WATCH_SECONDS="${NO_ORDER_WATCH_SECONDS:-12}"
# Al limpiar tras un fallo, lo que se espera a los relés que aún pueden abrir una orden.
CLEANUP_TIMEOUT_SECONDS="${CLEANUP_TIMEOUT_SECONDS:-120}"

ACTIVE_ORDER_STATUSES="PENDING,WITHDRAWN,CHARGING,REPAIRING,READY_FOR_SERVICE"
TECHNICIAN_ID="usr-smoke-technician"
TECHNICIAN_TOKEN=""
RELAYED_INCIDENTS=()
MAINTENANCE_STOPPED=0
ORDERS_CANCELLED=0

# --- Peticiones ---------------------------------------------------------------

call_as() {
  local token="$1" method="$2" url="$3"
  shift 3
  http_call "$method" "$url" \
    -H "Authorization: Bearer ${token}" \
    -H "X-Correlation-Id: $(uuid4)" "$@"
}

command_as() {
  local token="$1" url="$2" key="$3"
  shift 3
  call_as "$token" POST "$url" -H "Content-Type: application/json" -H "Idempotency-Key: ${key}" "$@"
}

report_incident() {
  local vehicle_id="$1" type="$2" key="$3"
  command_as "$ACCESS_TOKEN" "${INCIDENTS_URL}/incidents" "$key" \
    -d "{\"vehicleId\":\"${vehicle_id}\",\"type\":\"${type}\",\"description\":\"Smoke test report (${type})\"}"
}

get_incident() {
  call_as "$ACCESS_TOKEN" GET "${INCIDENTS_URL}/incidents/$1"
  assert_status 200 "GET /incidents/$1"
}

get_order() {
  call_as "$TECHNICIAN_TOKEN" GET "${MAINTENANCE_URL}/maintenance-orders/$1"
  assert_status 200 "GET /maintenance-orders/$1"
}

# Deja en ORDER_IDS las órdenes de un vehículo, separadas por espacios; el 2º argumento filtra por estado.
find_orders() {
  local vehicle_id="$1" filter="${2:+&status=$2}"
  call_as "$TECHNICIAN_TOKEN" GET "${MAINTENANCE_URL}/maintenance-orders?vehicleId=${vehicle_id}&limit=200${filter}"
  assert_status 200 "GET /maintenance-orders?vehicleId=${vehicle_id}"
  ORDER_IDS="$(python3 - "$BODY_FILE" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8"))["items"]
print(" ".join(sorted(item["maintenanceOrderId"] for item in items)))
PY
)"
}

# --- Esperas ------------------------------------------------------------------

wait_until_linked() {
  local incident_id="$1" timeout_secs="$2"
  local deadline=$(( $(date +%s) + timeout_secs ))
  local relay=""
  while [ "$(date +%s)" -le "$deadline" ]; do
    get_incident "$incident_id"
    relay="$(json_field maintenanceRelayStatus)"
    case "$relay" in
      LINKED) return 0 ;;
      PENDING) sleep 2 ;;
      *) fail "Relay of ${incident_id} ended in ${relay}: $(json_field maintenanceRelayLastError)" ;;
    esac
  done
  fail "Timed out (${timeout_secs}s) waiting for relay of ${incident_id} to be LINKED (last=${relay}, attempts=$(json_field maintenanceRelayAttempts), error=$(json_field maintenanceRelayLastError))"
}

wait_until_attempt_fails() {
  local incident_id="$1" timeout_secs="$2"
  local deadline=$(( $(date +%s) + timeout_secs ))
  while [ "$(date +%s)" -le "$deadline" ]; do
    get_incident "$incident_id"
    assert_eq "$(json_field maintenanceRelayStatus)" "PENDING" "relay status while maintenance is stopped"
    if [ -n "$(json_field maintenanceRelayLastError)" ]; then
      return 0
    fi
    sleep 1
  done
  fail "Timed out (${timeout_secs}s) waiting for a failed relay attempt of ${incident_id}"
}

# --- Limpieza -----------------------------------------------------------------

# No usa "docker compose start": relanzaría lambda-build, que recompila los jar que LocalStack tiene montados.
start_maintenance() {
  docker compose up -d --no-deps --no-recreate maintenance
  MAINTENANCE_STOPPED=0
}

wait_for_maintenance() {
  local deadline="$1"
  until curl -sf --max-time 3 -o /dev/null "${MAINTENANCE_URL}/health"; do
    if [ "$(date +%s)" -gt "$deadline" ]; then
      return 1
    fi
    sleep 1
  done
}

# Deja en SETTLED_ORDER la orden de la incidencia, o vacío si no tiene. Antes la cierra, para que no se
# envíe un relé que nunca salió; si ya salió, espera a que termine porque aún puede abrir la orden.
settle_relay_of() {
  local incident_id="$1" deadline="$2"
  SETTLED_ORDER=""
  command_as "$TECHNICIAN_TOKEN" "${INCIDENTS_URL}/incidents/${incident_id}/reject" "$(uuid4)" \
    -d '{"reason":"Smoke test cleanup"}'
  while [ "$(date +%s)" -le "$deadline" ]; do
    call_as "$TECHNICIAN_TOKEN" GET "${INCIDENTS_URL}/incidents/${incident_id}"
    if [ "$STATUS" = "200" ] && [ "$(json_field maintenanceRelayStatus)" != "PENDING" ]; then
      SETTLED_ORDER="$(json_field maintenanceOrderId)"
      return 0
    fi
    sleep 2
  done
  echo "WARN: relay of ${incident_id} is still pending; it may open an order later" >&2
}

# Como en el resto de la limpieza, un fallo solo se avisa: el script conserva su código de error.
cancel_if_active() {
  local order_url="${MAINTENANCE_URL}/maintenance-orders/$1"
  call_as "$TECHNICIAN_TOKEN" GET "$order_url"
  if [ "$STATUS" = "200" ] && [ "$(json_field status)" = "CANCELLED" ]; then
    return 0
  fi
  command_as "$TECHNICIAN_TOKEN" "${order_url}/cancel" "$(uuid4)" -d '{"reason":"Smoke test cleanup"}'
  if [ "$STATUS" = "200" ]; then
    echo "    -> $1 CANCELLED" >&2
  else
    echo "WARN: could not cancel $1 (HTTP ${STATUS:-n/a})" >&2
  fi
}

finish() {
  local exit_code=$?
  local deadline=$(( $(date +%s) + CLEANUP_TIMEOUT_SECONDS ))
  local incident_id
  trap - ERR
  trap '' INT TERM HUP
  set +e
  if [ "$MAINTENANCE_STOPPED" -ne 0 ]; then
    echo "Limpieza: arrancando maintenance" >&2
    start_maintenance >&2
  fi
  if [ "$ORDERS_CANCELLED" -eq 0 ] && [ "${#RELAYED_INCIDENTS[@]}" -gt 0 ]; then
    echo "Limpieza: cancelando las órdenes creadas (máximo ${CLEANUP_TIMEOUT_SECONDS}s)" >&2
    wait_for_maintenance "$deadline" || echo "WARN: maintenance is not healthy" >&2
    for incident_id in "${RELAYED_INCIDENTS[@]}"; do
      settle_relay_of "$incident_id" "$deadline"
      if [ -n "$SETTLED_ORDER" ]; then
        cancel_if_active "$SETTLED_ORDER"
      fi
    done
  fi
  cleanup
  exit "$exit_code"
}

trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

# --- Flujo --------------------------------------------------------------------

RUNNING_SERVICES="$(docker compose ps --status running --services)"
if ! grep -qx maintenance <<<"$RUNNING_SERVICES"; then
  fail "maintenance is not running in this Docker Compose project; run this script from the repository root"
fi

echo "1/12 POST /auth/register + POST /auth/login y token de técnico"
register_and_login_user "$IDENTITY_URL" "inc-smoke"
ACCESS_TOKEN="$SMOKE_ACCESS_TOKEN"
TECHNICIAN_TOKEN="$(python3 "${SCRIPT_DIR}/../../../tools/dev-token/make_token.py" maintenance "$TECHNICIAN_ID")"
echo "    -> 201 + 200 OK (userId=${SMOKE_USER_ID}, técnico=${TECHNICIAN_ID})"

echo "2/12 Seleccionar tres vehículos AVAILABLE sin orden activa en maintenance"
call_as "$ACCESS_TOKEN" GET "${AVAILABILITY_URL}/availability/vehicles?limit=200"
assert_status 200 "GET /availability/vehicles"
CANDIDATES="$(python3 - "$BODY_FILE" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8"))["items"]
print(" ".join(item["vehicleId"] for item in items if item["status"] == "AVAILABLE"))
PY
)"
SELECTED=()
for vehicle_id in $CANDIDATES; do
  find_orders "$vehicle_id" "$ACTIVE_ORDER_STATUSES"
  if [ -z "$ORDER_IDS" ]; then
    SELECTED+=("$vehicle_id")
  fi
  if [ "${#SELECTED[@]}" -eq 3 ]; then
    break
  fi
done
if [ "${#SELECTED[@]}" -lt 3 ]; then
  fail "Need 3 AVAILABLE vehicles without an active maintenance order, found ${#SELECTED[@]}"
fi
VEH_1="${SELECTED[0]}"
VEH_2="${SELECTED[1]}"
VEH_3="${SELECTED[2]}"
echo "    -> ${VEH_1}, ${VEH_2} y ${VEH_3}"

echo "3/12 POST /incidents (BREAKDOWN en ${VEH_1}) y repetición con la misma Idempotency-Key"
KEY_1="$(uuid4)"
report_incident "$VEH_1" BREAKDOWN "$KEY_1"
assert_status 201 "POST /incidents (${VEH_1})"
INC_1="$(json_field incidentId)"
RELAYED_INCIDENTS+=("$INC_1")
assert_eq "$(json_field status)" "OPEN" "incident status"
assert_eq "$(json_field vehicleId)" "$VEH_1" "incident vehicleId"
assert_eq "$(json_field maintenanceRelayStatus)" "PENDING" "relay status after creation"
report_incident "$VEH_1" BREAKDOWN "$KEY_1"
assert_status 200 "POST /incidents repeated with the same Idempotency-Key"
assert_eq "$(json_field incidentId)" "$INC_1" "repeated incidentId"
echo "    -> 201 Created y 200 OK (incidentId=${INC_1}, relé PENDING)"

echo "4/12 Esperando a que el relé abra la orden (timeout=${RELAY_TIMEOUT_SECONDS}s)"
wait_until_linked "$INC_1" "$RELAY_TIMEOUT_SECONDS"
ORDER_1="$(json_field maintenanceOrderId)"
get_order "$ORDER_1"
assert_eq "$(json_field vehicleId)" "$VEH_1" "order vehicleId"
assert_eq "$(json_field reason)" "BREAKDOWN" "order reason"
assert_eq "$(json_field status)" "PENDING" "order status"
echo "    -> LINKED a ${ORDER_1} (BREAKDOWN, PENDING en maintenance)"

echo "5/12 Segunda incidencia de ${VEH_1} (LOCK_ISSUE) -> misma orden"
report_incident "$VEH_1" LOCK_ISSUE "$(uuid4)"
assert_status 201 "POST /incidents (second report of ${VEH_1})"
INC_2="$(json_field incidentId)"
RELAYED_INCIDENTS+=("$INC_2")
wait_until_linked "$INC_2" "$RELAY_TIMEOUT_SECONDS"
assert_eq "$(json_field maintenanceOrderId)" "$ORDER_1" "order linked to the second incident"
find_orders "$VEH_1" "$ACTIVE_ORDER_STATUSES"
assert_eq "$ORDER_IDS" "$ORDER_1" "active orders of ${VEH_1}"
echo "    -> ${INC_2} LINKED a ${ORDER_1}, única orden activa del vehículo"

echo "6/12 MISSING_VEHICLE en ${VEH_2} -> sin orden (vigilado ${NO_ORDER_WATCH_SECONDS}s)"
find_orders "$VEH_2"
ORDERS_BEFORE="$ORDER_IDS"
report_incident "$VEH_2" MISSING_VEHICLE "$(uuid4)"
assert_status 201 "POST /incidents (MISSING_VEHICLE)"
INC_MISSING="$(json_field incidentId)"
WATCH_END=$(( $(date +%s) + NO_ORDER_WATCH_SECONDS ))
while :; do
  get_incident "$INC_MISSING"
  assert_eq "$(json_field maintenanceRelayStatus)" "NOT_APPLICABLE" "MISSING_VEHICLE relay status"
  assert_eq "$(json_field maintenanceOrderId)" "" "MISSING_VEHICLE maintenanceOrderId"
  find_orders "$VEH_2"
  assert_eq "$ORDER_IDS" "$ORDERS_BEFORE" "orders of ${VEH_2}"
  if [ "$(date +%s)" -ge "$WATCH_END" ]; then
    break
  fi
  sleep 2
done
echo "    -> ${INC_MISSING} NOT_APPLICABLE y ninguna orden nueva en maintenance"

echo "7/12 El técnico inicia y resuelve ${INC_1}"
command_as "$TECHNICIAN_TOKEN" "${INCIDENTS_URL}/incidents/${INC_1}/start" "$(uuid4)"
assert_status 200 "POST /incidents/${INC_1}/start"
assert_eq "$(json_field status)" "IN_PROGRESS" "started incident status"
assert_eq "$(json_field technicianId)" "$TECHNICIAN_ID" "started incident technicianId"
command_as "$TECHNICIAN_TOKEN" "${INCIDENTS_URL}/incidents/${INC_1}/resolve" "$(uuid4)" \
  -d '{"resolution":"Smoke test resolution"}'
assert_status 200 "POST /incidents/${INC_1}/resolve"
assert_eq "$(json_field status)" "RESOLVED" "resolved incident status"
get_order "$ORDER_1"
assert_eq "$(json_field status)" "PENDING" "order status after resolving the incident"
echo "    -> ${INC_1} RESOLVED y ${ORDER_1} sigue PENDING en maintenance"

echo "8/12 docker compose stop maintenance y POST /incidents (VANDALISM en ${VEH_3})"
MAINTENANCE_STOPPED=1
docker compose stop maintenance
report_incident "$VEH_3" VANDALISM "$(uuid4)"
assert_status 201 "POST /incidents while maintenance is stopped"
INC_3="$(json_field incidentId)"
RELAYED_INCIDENTS+=("$INC_3")
assert_eq "$(json_field maintenanceRelayStatus)" "PENDING" "relay status after creation"
http_call GET "${INCIDENTS_URL}/health"
assert_status 200 "GET /health of incidents while maintenance is stopped"
assert_eq "$(json_field checks.maintenance)" "DOWN" "maintenance check in GET /health"
echo "    -> 201 Created (incidentId=${INC_3}) y /health 200 con maintenance DOWN"

echo "9/12 Esperando un intento fallido con maintenance parado (timeout=${RELAY_TIMEOUT_SECONDS}s)"
wait_until_attempt_fails "$INC_3" "$RELAY_TIMEOUT_SECONDS"
echo "    -> relé PENDING, intentos=$(json_field maintenanceRelayAttempts), error='$(json_field maintenanceRelayLastError)'"

echo "10/12 Arrancar maintenance con docker compose y espera del relé sin más comandos (timeout=${RECOVERY_TIMEOUT_SECONDS}s)"
start_maintenance
wait_until_linked "$INC_3" "$RECOVERY_TIMEOUT_SECONDS"
ORDER_3="$(json_field maintenanceOrderId)"
echo "    -> ${INC_3} LINKED a ${ORDER_3} tras $(json_field maintenanceRelayAttempts) intentos"

echo "11/12 GET /maintenance-orders/${ORDER_3}"
get_order "$ORDER_3"
assert_eq "$(json_field vehicleId)" "$VEH_3" "order vehicleId"
assert_eq "$(json_field reason)" "VANDALISM" "order reason"
assert_eq "$(json_field status)" "PENDING" "order status"
echo "    -> VANDALISM, PENDING"

echo "12/12 Cancelar las órdenes creadas"
for order_id in "$ORDER_1" "$ORDER_3"; do
  command_as "$TECHNICIAN_TOKEN" "${MAINTENANCE_URL}/maintenance-orders/${order_id}/cancel" "$(uuid4)" \
    -d '{"reason":"Smoke test finished"}'
  assert_status 200 "POST /maintenance-orders/${order_id}/cancel"
  assert_eq "$(json_field status)" "CANCELLED" "cancelled order status"
done
ORDERS_CANCELLED=1
echo "    -> ${ORDER_1} y ${ORDER_3} CANCELLED"

echo "End-to-end incident flow smoke test PASSED!"
