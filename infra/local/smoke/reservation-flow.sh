#!/usr/bin/env bash
# Prueba de humo de extremo a extremo del flujo de reservas y expiración automática
# (bloque A: identity + availability + reservations + Lambda reservation-expiration):
#   register + login -> 2 vehículos AVAILABLE -> reservar V1 -> GET reserva y hold (heldByRequester)
#   -> availability pasa V1 a RESERVED -> 2ª reserva en V2 devuelve 409 active-reservation-exists
#   -> cancelar V1 -> availability devuelve V1 a AVAILABLE -> reservar V2 y esperar sin comandos
#   adicionales al barrido automático de EventBridge/Lambda (comprobado en availability == AVAILABLE)
#   -> comprobar reservation-expiration-dlq vacía.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SMOKE_NAME="reservation-flow"
SMOKE_LOG_SERVICES="identity availability reservations rides"
# shellcheck source=infra/local/smoke/lib.sh
source "${SCRIPT_DIR}/lib.sh"
init_smoke_traps

IDENTITY_URL="${IDENTITY_URL:-http://localhost:8091}"
AVAILABILITY_URL="${AVAILABILITY_URL:-http://localhost:8082}"
RESERVATIONS_URL="${RESERVATIONS_URL:-http://localhost:8093}"
RIDES_URL="${RIDES_URL:-http://localhost:8094}"
POLL_TIMEOUT_SECONDS="${POLL_TIMEOUT_SECONDS:-30}"
EXPIRATION_WAIT_SECONDS="${EXPIRATION_WAIT_SECONDS:-}"
EXPIRATION_TICK_SECONDS="${EXPIRATION_TICK_SECONDS:-60}"
EXPIRATION_MARGIN_SECONDS="${EXPIRATION_MARGIN_SECONDS:-45}"
MAX_AUTO_EXPIRATION_TTL_SECONDS="${MAX_AUTO_EXPIRATION_TTL_SECONDS:-300}"

poll_reservation_status() {
  local reservation_id="$1"
  local expected_status="$2"
  local timeout_secs="$3"
  local deadline=$(( $(date +%s) + timeout_secs ))
  local last_status=""

  while [ "$(date +%s)" -le "$deadline" ]; do
    http_call GET "${RESERVATIONS_URL}/reservations/${reservation_id}" \
      -H "Authorization: Bearer ${ACCESS_TOKEN}" \
      -H "X-Correlation-Id: $(uuid4)"
    assert_status 200 "GET /reservations/${reservation_id}"
    last_status="$(json_field status)"
    if [ "$last_status" = "$expected_status" ]; then
      return 0
    fi
    sleep 2
  done
  fail "Timed out (${timeout_secs}s) waiting for reservation ${reservation_id} status=${expected_status} (last=${last_status})"
}

poll_vehicle_status() {
  local vehicle_id="$1"
  local expected_status="$2"
  local timeout_secs="$3"
  local deadline=$(( $(date +%s) + timeout_secs ))
  local last_status=""

  while [ "$(date +%s)" -le "$deadline" ]; do
    http_call GET "${AVAILABILITY_URL}/availability/vehicles/${vehicle_id}" \
      -H "Authorization: Bearer ${ACCESS_TOKEN}" \
      -H "X-Correlation-Id: $(uuid4)"
    assert_status 200 "GET /availability/vehicles/${vehicle_id}"
    last_status="$(json_field status)"
    if [ "$last_status" = "$expected_status" ]; then
      return 0
    fi
    sleep 2
  done
  fail "Timed out (${timeout_secs}s) waiting for vehicle ${vehicle_id} status=${expected_status} in availability (last=${last_status})"
}

echo "1/14 POST /auth/register + POST /auth/login"
register_and_login_user "$IDENTITY_URL" "res-smoke"
USER_ID="$SMOKE_USER_ID"
ACCESS_TOKEN="$SMOKE_ACCESS_TOKEN"
echo "    -> 201 + 200 OK (userId=${USER_ID})"

echo "2/14 GET /availability/vehicles (seleccionar dos vehículos AVAILABLE)"
http_call GET "${AVAILABILITY_URL}/availability/vehicles?limit=50" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 200 "GET /availability/vehicles"
read -r VEH_1 VEH_2 < <(python3 - "$BODY_FILE" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8")).get("items", [])
avail = [item["vehicleId"] for item in items if item.get("status") == "AVAILABLE"]
if len(avail) < 2:
    sys.exit("Need at least 2 AVAILABLE vehicles in availability")
print(avail[0], avail[1])
PY
)
echo "    -> Vehículos seleccionados: ${VEH_1} y ${VEH_2}"

echo "3/14 POST /reservations sobre ${VEH_1}"
http_call POST "${RESERVATIONS_URL}/reservations" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"vehicleId\":\"${VEH_1}\"}"
assert_status 201 "POST /reservations (${VEH_1})"
RES_1="$(json_field reservationId)"
assert_eq "$(json_field status)" "ACTIVE" "reservation 1 status"
assert_eq "$(json_field vehicleId)" "$VEH_1" "reservation 1 vehicleId"
echo "    -> 201 Created (reservationId=${RES_1})"

echo "4/14 GET /reservations/${RES_1} y GET /reservations/vehicles/${VEH_1}/hold"
http_call GET "${RESERVATIONS_URL}/reservations/${RES_1}" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 200 "GET /reservations/${RES_1}"
assert_eq "$(json_field status)" "ACTIVE" "GET reservation status"

http_call GET "${RESERVATIONS_URL}/reservations/vehicles/${VEH_1}/hold" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "X-Correlation-Id: $(uuid4)"
assert_status 200 "GET /reservations/vehicles/${VEH_1}/hold"
assert_eq "$(json_field held)" "true" "hold.held"
assert_eq "$(json_field heldByRequester)" "true" "hold.heldByRequester"
assert_eq "$(json_field reservationId)" "$RES_1" "hold.reservationId"
echo "    -> 200 OK (held=true, heldByRequester=true, reservationId=${RES_1})"

echo "5/14 Esperando a que availability pase ${VEH_1} a RESERVED (timeout=${POLL_TIMEOUT_SECONDS}s)"
poll_vehicle_status "$VEH_1" "RESERVED" "$POLL_TIMEOUT_SECONDS"
echo "    -> ${VEH_1} está RESERVED en availability"

echo "6/14 Segunda reserva del mismo usuario sobre ${VEH_2} -> 409 active-reservation-exists"
http_call POST "${RESERVATIONS_URL}/reservations" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"vehicleId\":\"${VEH_2}\"}"
assert_status 409 "POST /reservations (segunda reserva)"
assert_eq "$(json_field type)" "/problems/active-reservation-exists" "409 problem type"
assert_eq "$(json_field existingReservationId)" "$RES_1" "existingReservationId"
echo "    -> 409 /problems/active-reservation-exists (existingReservationId=${RES_1})"

echo "7/14 POST /reservations/${RES_1}/cancel"
http_call POST "${RESERVATIONS_URL}/reservations/${RES_1}/cancel" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d '{"reason":"Smoke test voluntary cancellation"}'
assert_status 200 "POST /reservations/${RES_1}/cancel"
assert_eq "$(json_field status)" "CANCELLED" "cancelled status"
echo "    -> 200 OK (status=CANCELLED)"

echo "8/14 Esperando a que availability devuelva ${VEH_1} a AVAILABLE (timeout=${POLL_TIMEOUT_SECONDS}s)"
poll_vehicle_status "$VEH_1" "AVAILABLE" "$POLL_TIMEOUT_SECONDS"
echo "    -> ${VEH_1} volvió a AVAILABLE en availability"

echo "9/14 Flujo viaje con reserva: reservar ${VEH_1} -> iniciar viaje -> CONVERTED + IN_USE -> finalizar con coste -> AVAILABLE"
http_call POST "${RESERVATIONS_URL}/reservations" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"vehicleId\":\"${VEH_1}\"}"
assert_status 201 "POST /reservations (${VEH_1} para viaje)"
RES_RIDE="$(json_field reservationId)"
poll_vehicle_status "$VEH_1" "RESERVED" "$POLL_TIMEOUT_SECONDS"
echo "    -> Reserva ${RES_RIDE} creada y ${VEH_1} en RESERVED"

echo "10/14 POST /rides con reservationId=${RES_RIDE}"
http_call POST "${RIDES_URL}/rides" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"vehicleId\":\"${VEH_1}\",\"reservationId\":\"${RES_RIDE}\"}"
assert_status 201 "POST /rides (${VEH_1}, ${RES_RIDE})"
RIDE_1="$(json_field rideId)"
assert_eq "$(json_field status)" "ACTIVE" "ride status"
assert_eq "$(json_field reservationId)" "$RES_RIDE" "ride reservationId"
echo "    -> 201 Created (rideId=${RIDE_1})"

echo "11/14 Esperando a que ${RES_RIDE} pase a CONVERTED y ${VEH_1} a IN_USE (timeout=${POLL_TIMEOUT_SECONDS}s)"
poll_reservation_status "$RES_RIDE" "CONVERTED" "$POLL_TIMEOUT_SECONDS"
assert_eq "$(json_field rideId)" "$RIDE_1" "converted reservation rideId"
poll_vehicle_status "$VEH_1" "IN_USE" "$POLL_TIMEOUT_SECONDS"
echo "    -> ${RES_RIDE} CONVERTED y ${VEH_1} IN_USE"

echo "12/14 POST /rides/${RIDE_1}/finish y espera de retorno a AVAILABLE"
http_call POST "${RIDES_URL}/rides/${RIDE_1}/finish" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d '{"destinationZoneId":"tafira","distanceKm":1.2}'
assert_status 200 "POST /rides/${RIDE_1}/finish"
assert_eq "$(json_field status)" "FINISHED" "finished ride status"
COST_INFO="$(python3 - "$BODY_FILE" <<'PY'
import json, sys
body = json.load(open(sys.argv[1], encoding="utf-8"))
cost = body.get("preliminaryCost") or {}
amount = cost.get("amount")
currency = cost.get("currency")
if currency != "EUR" or amount is None or float(amount) <= 0:
    sys.exit(f"Invalid preliminaryCost: {cost}")
print(f"{amount} {currency}")
PY
)"
poll_vehicle_status "$VEH_1" "AVAILABLE" "$POLL_TIMEOUT_SECONDS"
echo "    -> 200 OK (coste=${COST_INFO}) y ${VEH_1} volvió a AVAILABLE"

echo "13/14 POST /reservations sobre ${VEH_2} y espera del barrido automático (EventBridge + Lambda)"
http_call POST "${RESERVATIONS_URL}/reservations" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuid4)" \
  -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"vehicleId\":\"${VEH_2}\"}"
assert_status 201 "POST /reservations (${VEH_2})"
RES_2="$(json_field reservationId)"
RES_2_EXPIRES_AT="$(json_field expiresAt)"
echo "    -> 201 Created (reservationId=${RES_2}, expiresAt=${RES_2_EXPIRES_AT})"

# Calcula el plazo de espera a partir del expiresAt devuelto por el 201 + 1 tick de EventBridge + margen.
# Falla enseguida si el TTL configurado (p. ej. 15 min por defecto) supera el límite o el timeout explícito.
read -r REMAINING_SECS EFFECTIVE_EXPIRATION_WAIT < <(python3 - \
  "$RES_2_EXPIRES_AT" "$EXPIRATION_TICK_SECONDS" "$EXPIRATION_MARGIN_SECONDS" \
  "$MAX_AUTO_EXPIRATION_TTL_SECONDS" "$EXPIRATION_WAIT_SECONDS" <<'PY'
import datetime, math, sys

expires_raw, tick_s, margin_s, max_auto_ttl_s, override_raw = sys.argv[1:6]
tick = int(tick_s)
margin = int(margin_s)
max_auto_ttl = int(max_auto_ttl_s)

expires_at = datetime.datetime.fromisoformat(expires_raw.replace("Z", "+00:00"))
now = datetime.datetime.now(datetime.timezone.utc)
remaining = max(0, math.ceil((expires_at - now).total_seconds()))
recommended_wait = remaining + tick + margin

if override_raw:
    wait = int(override_raw)
    min_needed = remaining + tick
    if wait < min_needed:
        sys.exit(
            f"EXPIRATION_WAIT_SECONDS={wait}s is too short for expiresAt={expires_raw} "
            f"(expires in {remaining}s; need at least {min_needed}s = remaining + 1 tick). "
            "Set RESERVATION_TTL_MINUTES=2 in .env or increase EXPIRATION_WAIT_SECONDS."
        )
else:
    if remaining > max_auto_ttl:
        sys.exit(
            f"Reservation expires in {remaining}s (expiresAt={expires_raw}), which exceeds "
            f"MAX_AUTO_EXPIRATION_TTL_SECONDS={max_auto_ttl}s (is RESERVATION_TTL_MINUTES still at 15?). "
            "Set RESERVATION_TTL_MINUTES=2 in .env before starting Docker Compose, "
            "or explicitly set EXPIRATION_WAIT_SECONDS."
        )
    wait = recommended_wait

print(remaining, wait)
PY
)

poll_vehicle_status "$VEH_2" "RESERVED" "$POLL_TIMEOUT_SECONDS"
echo "    -> ${VEH_2} está RESERVED en availability; esperando barrido automático sin más comandos (vence en ~${REMAINING_SECS}s, timeout=${EFFECTIVE_EXPIRATION_WAIT}s)..."
# La expiración se comprueba porque availability vuelve a AVAILABLE (vía evento ReservationExpired
# publicado por el barrido de la Lambda), NO con GET /reservations/{id} (que proyecta perezosamente).
poll_vehicle_status "$VEH_2" "AVAILABLE" "$EFFECTIVE_EXPIRATION_WAIT"
echo "    -> ${VEH_2} volvió a AVAILABLE tras el barrido automático (ReservationExpired propagado)"

echo "14/14 Verificando que reservation-expiration-dlq permanece vacía (visibles + no visibles)"
# Nota: con maximum_retry_attempts=2, un fallo asíncrono de Lambda tarda hasta ~192 s (~60 s + ~120 s
# + tiempo de ejecución) en aterrizar en la DLQ; esta comprobación garantiza que no hay fallos previos
# acumulados ni mensajes en vuelo en reservation-expiration-dlq.
if ! command -v docker >/dev/null 2>&1; then
  fail "docker CLI is required to verify reservation-expiration-dlq"
fi
DLQ_ATTRS_JSON="$(docker compose exec -T localstack awslocal sqs get-queue-attributes \
  --queue-url http://localhost:4566/000000000000/reservation-expiration-dlq \
  --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible \
  --output json)" || fail "Could not query reservation-expiration-dlq in LocalStack"
DLQ_TOTAL="$(python3 - "$DLQ_ATTRS_JSON" <<'PY'
import json, sys
attrs = json.loads(sys.argv[1]).get("Attributes", {})
if "ApproximateNumberOfMessages" not in attrs or "ApproximateNumberOfMessagesNotVisible" not in attrs:
    sys.exit("Missing SQS queue attributes in response")
visible = int(attrs["ApproximateNumberOfMessages"])
in_flight = int(attrs["ApproximateNumberOfMessagesNotVisible"])
print(visible + in_flight)
PY
)"
assert_eq "$DLQ_TOTAL" "0" "reservation-expiration-dlq total messages (visible + not visible)"
echo "    -> reservation-expiration-dlq vacía (0 mensajes visibles y 0 no visibles)"

echo "End-to-end reservation flow smoke test PASSED!"
