#!/usr/bin/env bash
# Prueba de humo de extremo a extremo de la app de usuario (bloque A), con todas las peticiones a través de su nginx:
#   página, CSP y rutas rechazadas -> register + login -> perfil editado con su version
#   -> reservar (repetición con la misma Idempotency-Key, 2ª reserva 409) -> viajar con la reserva (CONVERTED, 2º viaje
#   409) y terminar en otra zona con coste y duración -> vehículo AVAILABLE en el destino -> historial del viaje
#   -> incidencia con ubicación -> baja del perfil y de la cuenta.
# Se puede repetir sobre el mismo entorno: si falla a medias, termina el viaje o cancela la reserva que haya quedado.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SMOKE_NAME="user-app-flow"
# shellcheck disable=SC2034
SMOKE_LOG_SERVICES="user-app identity profiles availability reservations rides history incidents"
# shellcheck source=infra/local/smoke/lib.sh
source "${SCRIPT_DIR}/lib.sh"
init_smoke_traps

APP_URL="${APP_URL:-http://localhost:8096}"
API_URL="${APP_URL}/api"
POLL_TIMEOUT_SECONDS="${POLL_TIMEOUT_SECONDS:-60}"
# Intentos de un POST con la misma clave, como hace la app: iniciar un viaje puede tardar más que el corte de curl.
MAX_POST_ATTEMPTS="${MAX_POST_ATTEMPTS:-5}"
# Plazo de cada espera al limpiar tras un fallo: más que el peor caso de un POST /rides que siguiera en marcha.
CLEANUP_TIMEOUT_SECONDS="${CLEANUP_TIMEOUT_SECONDS:-30}"
EXPECTED_CSP="default-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
EXPECTED_PERMISSIONS="geolocation=(self), camera=(), microphone=(), payment=()"
HEADERS_FILE="$(mktemp)"
ACCESS_TOKEN=""
USER_ID=""
# Lo que hay que deshacer si el script no llega al final
TRIP_OPEN=0
RESERVATION=""
RIDE_REQUESTED=0
RIDE=""

# --- Peticiones ---------------------------------------------------------------

call() {
  local method="$1" path="$2"
  shift 2
  http_call "$method" "${API_URL}${path}" \
    -H "Authorization: Bearer ${ACCESS_TOKEN}" \
    -H "X-Correlation-Id: $(uuid4)" "$@"
}

# GET sin token que deja además las cabeceras de la respuesta en HEADERS_FILE.
fetch() {
  http_call GET "$@" -D "$HEADERS_FILE"
}

# Valor de una cabecera; si llega repetida, una línea por cada una.
header() {
  tr -d '\r' < "$HEADERS_FILE" | sed -n "s/^$1: //Ip"
}

# assert_headers <petición> <Cache-Control>: las cabeceras que pone nginx, enteras y una sola vez.
assert_headers() {
  local label="$1" cache_control="$2"
  assert_eq "$(header Content-Security-Policy)" "$EXPECTED_CSP" "CSP of ${label}"
  assert_eq "$(header X-Content-Type-Options)" "nosniff" "X-Content-Type-Options of ${label}"
  assert_eq "$(header Referrer-Policy)" "no-referrer" "Referrer-Policy of ${label}"
  assert_eq "$(header Permissions-Policy)" "$EXPECTED_PERMISSIONS" "Permissions-Policy of ${label}"
  assert_eq "$(header Cache-Control)" "$cache_control" "Cache-Control of ${label}"
}

# Sin respuesta, con un error temporal o con un choque de escrituras se repite la misma petición con la misma clave.
post_with_key() {
  local path="$1" key="$2" body="$3"
  local attempt
  for (( attempt = 1; attempt <= MAX_POST_ATTEMPTS; attempt++ )); do
    if call POST "$path" -H "Content-Type: application/json" -H "Idempotency-Key: ${key}" -d "$body"; then
      case "$STATUS" in
        429 | 5??) ;;
        409) [ "$(json_field type)" = "/problems/concurrent-update" ] || return 0 ;;
        *) return 0 ;;
      esac
    fi
    echo "    (intento ${attempt} de POST ${path}: HTTP ${STATUS:-000})" >&2
    sleep 1
  done
}

# 201, o 200 si una repetición encuentra lo que creó un intento cuya respuesta se perdió.
assert_created() {
  if [ "$STATUS" != "200" ]; then
    assert_status 201 "$1"
  fi
}

assert_problem() {
  local status="$1" type="$2" label="$3"
  assert_status "$status" "$label"
  assert_eq "$(json_field type)" "/problems/${type}" "problem type of ${label}"
}

# poll <segundos> <ruta> <comprobación>...: repite un GET hasta que la comprobación, que lee BODY_FILE, lo acepta.
# Un 404 es "todavía no", y un corte o un error temporal se vuelve a intentar; cualquier otra respuesta no va a cambiar.
poll() {
  local timeout_secs="$1" path="$2"
  shift 2
  local deadline=$(( $(date +%s) + timeout_secs ))
  while [ "$(date +%s)" -le "$deadline" ]; do
    if call GET "$path"; then
      case "$STATUS" in
        200) if "$@"; then return 0; fi ;;
        404 | 429 | 5??) ;;
        *) return 1 ;;
      esac
    fi
    sleep 1
  done
  return 1
}

wait_for() {
  local path="$1" label="$2"
  shift 2
  if ! poll "$POLL_TIMEOUT_SECONDS" "$path" "$@"; then
    fail "Gave up waiting for ${label} (timeout=${POLL_TIMEOUT_SECONDS}s, last HTTP ${STATUS:-000})"
  fi
}

has_status() {
  [ "$(json_field status)" = "$1" ]
}

is_available_in() {
  [ "$(json_field status)" = "AVAILABLE" ] && [ "$(json_field zoneId)" = "$1" ]
}

# has_items <campo> <valor>...: la página contiene un elemento con cada valor
has_items() {
  python3 - "$BODY_FILE" "$@" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8"))["items"]
sys.exit(0 if set(sys.argv[3:]) <= {item[sys.argv[2]] for item in items} else 1)
PY
}

has_any_item() {
  [ -n "$(first_item_id vehicleId)" ]
}

first_item_id() {
  python3 - "$BODY_FILE" "$1" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8"))["items"]
print(items[0][sys.argv[2]] if items else "")
PY
}

# --- Limpieza -----------------------------------------------------------------

# Un fallo aquí solo se avisa: el script conserva su código de error.

# find_active <ruta del listado> <campo>: deja en FOUND la reserva o el viaje activo de la persona, o vacío si no hay.
# Se mira durante CLEANUP_TIMEOUT_SECONDS: el listado va con retraso y un POST interrumpido puede acabar más tarde.
find_active() {
  FOUND=""
  if poll "$CLEANUP_TIMEOUT_SECONDS" "$1?userId=${USER_ID}&status=ACTIVE" has_any_item; then
    FOUND="$(first_item_id "$2")"
  elif [ "$STATUS" != "200" ]; then
    echo "Limpieza: no se ha podido consultar $1 (HTTP ${STATUS:-000})" >&2
    return 1
  fi
}

# Falla si el viaje no ha quedado terminado.
finish_ride() {
  local path="/rides/rides/${RIDE}"
  if poll "$CLEANUP_TIMEOUT_SECONDS" "$path" true && has_status FINISHED; then
    return 0
  fi
  # Como en el flujo, el fin no puede adelantar al inicio en availability; ni, abajo, la cancelación a la reserva
  poll "$CLEANUP_TIMEOUT_SECONDS" "/availability/availability/vehicles/${VEHICLE}" has_status IN_USE
  post_with_key "${path}/finish" "$(uuid4)" "{\"destinationZoneId\":\"${ORIGIN_ZONE}\"}"
  # Un fin interrumpido ha podido aplicarse justo antes: cuenta cómo queda el viaje, no la respuesta
  [ "$STATUS" = "200" ] || { call GET "$path" && has_status FINISHED; }
}

# Falla si la reserva sigue activa.
cancel_reservation() {
  local path="/reservations/reservations/${RESERVATION}"
  if poll "$CLEANUP_TIMEOUT_SECONDS" "$path" true && ! has_status ACTIVE; then
    return 0
  fi
  poll "$CLEANUP_TIMEOUT_SECONDS" "/availability/availability/vehicles/${VEHICLE}" has_status RESERVED
  post_with_key "${path}/cancel" "$(uuid4)" '{"reason":"Smoke test cleanup"}'
  [ "$STATUS" = "200" ] || { call GET "$path" && [ "$STATUS" = "200" ] && ! has_status ACTIVE; }
}

# Primero el viaje: si existe, su inicio ya convierte la reserva y no hay nada que cancelar.
end_trip() {
  if [ -z "$RIDE" ] && [ "$RIDE_REQUESTED" -ne 0 ]; then
    find_active /rides/rides rideId || return 1
    RIDE="$FOUND"
  fi
  if [ -n "$RIDE" ]; then
    finish_ride
    return
  fi
  if [ -z "$RESERVATION" ]; then
    find_active /reservations/reservations reservationId || return 1
    RESERVATION="$FOUND"
  fi
  [ -z "$RESERVATION" ] || cancel_reservation
}

release_vehicle() {
  echo "Limpieza: liberando ${VEHICLE}" >&2
  if end_trip \
    && poll "$CLEANUP_TIMEOUT_SECONDS" "/availability/availability/vehicles/${VEHICLE}" has_status AVAILABLE; then
    echo "Limpieza: ${VEHICLE} AVAILABLE (viaje: ${RIDE:-ninguno}, reserva: ${RESERVATION:-ninguna})" >&2
  else
    echo "Limpieza: NO se ha podido liberar ${VEHICLE} (viaje: ${RIDE:-desconocido}, reserva: ${RESERVATION:-desconocida}, último HTTP ${STATUS:-000}). Una reserva caduca sola; un viaje hay que terminarlo" >&2
  fi
}

finish() {
  local exit_code=$?
  trap - ERR
  trap '' INT TERM HUP
  set +e
  if [ "$TRIP_OPEN" -ne 0 ]; then
    release_vehicle
  fi
  cleanup
  rm -f "$HEADERS_FILE"
  exit "$exit_code"
}

trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

# --- Flujo --------------------------------------------------------------------

echo "1/13 La página, sus activos, las cabeceras de nginx, /health y las rutas que no reenvía"
fetch "${APP_URL}/"
assert_status 200 "GET /"
assert_headers "GET /" "no-cache"
grep -q '<div id="app">' "$BODY_FILE" || fail "GET / did not return the app page"
SCRIPT_PATH="$(grep -o '/assets/[^"]*\.js' "$BODY_FILE" | head -n 1)"
fetch "${APP_URL}${SCRIPT_PATH}"
assert_status 200 "GET ${SCRIPT_PATH}"
assert_headers "GET ${SCRIPT_PATH}" "public, max-age=31536000, immutable"
fetch "${APP_URL}/assets/missing.js"
assert_status 404 "GET /assets/missing.js"
assert_headers "GET /assets/missing.js" "no-store"
http_call GET "${APP_URL}/health"
assert_status 200 "GET /health"
assert_eq "$(json_field service) $(json_field status)" "user-app UP" "service and status in GET /health"
# Sin token, un servicio respondería 401: el 404 demuestra que la petición no ha salido de nginx.
for path in /unknown/things /maintenance/maintenance-orders /zones/health "/zones/zones%0d%0aX-Smoke:1" "/zones/zones%3Fa=1" \
  "/zones/zones%23a" "/zones/zo%20nes" "/rides/..%2Fidentity/users" "/rides/%2e%2e/identity/users"; do
  http_call GET "${API_URL}${path}" --path-as-is -w '%{http_code} %{content_type}'
  assert_status "404 application/problem+json" "GET /api${path}"
  assert_eq "$(json_field type)" "/problems/not-found" "problem type of GET /api${path}"
done
CORRELATION_ID="$(uuid4)"
fetch "${API_URL}/zones/zones" -H "X-Correlation-Id: ${CORRELATION_ID}"
assert_problem 401 unauthorized "GET /zones without a token"
assert_headers "GET /zones without a token" "no-store"
assert_eq "$(json_field correlationId)" "$CORRELATION_ID" "correlationId that reached zones"
assert_eq "$(header X-Correlation-Id)" "$CORRELATION_ID" "X-Correlation-Id answered by zones"
echo "    -> cabeceras exactas en la página, los activos y la API; 404 problem+json en las rutas rechazadas"

echo "2/13 POST /auth/register + POST /auth/login"
register_and_login_user "${API_URL}/identity" "app-smoke"
ACCESS_TOKEN="$SMOKE_ACCESS_TOKEN"
USER_ID="$SMOKE_USER_ID"
echo "    -> 201 + 200 OK (userId=${USER_ID})"

echo "3/13 Esperar el perfil (timeout=${POLL_TIMEOUT_SECONDS}s) y editarlo con su version"
wait_for "/profiles/profiles/me" "the profile projected from UserRegistered" has_status ACTIVE
VERSION="$(json_field version)"
PROFILE_CHANGE="{\"version\":${VERSION},\"fullName\":\"Smoke App User\",\"preferredVehicleType\":\"BIKE\"}"
call PATCH "/profiles/profiles/me" -H "Content-Type: application/json" -d "$PROFILE_CHANGE"
assert_status 200 "PATCH /profiles/me"
assert_eq "$(json_field fullName)" "Smoke App User" "edited fullName"
assert_eq "$(json_field version)" "$(( VERSION + 1 ))" "profile version after the edit"
call PATCH "/profiles/profiles/me" -H "Content-Type: application/json" -d "$PROFILE_CHANGE"
assert_problem 409 concurrent-update "PATCH /profiles/me with an old version"
echo "    -> 200 OK (version ${VERSION} -> $(( VERSION + 1 ))) y 409 concurrent-update con la version antigua"

echo "4/13 Elegir dos vehículos AVAILABLE y una zona de destino distinta de la de origen"
call GET "/availability/availability/vehicles?status=AVAILABLE&limit=2"
assert_status 200 "GET /availability/vehicles"
read -r VEHICLE ORIGIN_ZONE OTHER_VEHICLE < <(python3 - "$BODY_FILE" <<'PY'
import json, sys
items = json.load(open(sys.argv[1], encoding="utf-8"))["items"]
# Más de 2 querría decir que la consulta (limit=2) se ha perdido por el camino
if len(items) != 2:
    sys.exit(f"Expected exactly 2 AVAILABLE vehicles with limit=2, got {len(items)}")
print(items[0]["vehicleId"], items[0]["zoneId"], items[1]["vehicleId"])
PY
)
call GET "/zones/zones"
assert_status 200 "GET /zones"
DESTINATION_ZONE="$(python3 - "$BODY_FILE" "$ORIGIN_ZONE" <<'PY'
import json, sys
zones = [zone["zoneId"] for zone in json.load(open(sys.argv[1], encoding="utf-8"))["items"]]
print(next(zone for zone in zones if zone != sys.argv[2]))
PY
)"
echo "    -> ${VEHICLE}, de ${ORIGIN_ZONE} a ${DESTINATION_ZONE}, y ${OTHER_VEHICLE} para los intentos rechazados"

echo "5/13 POST /reservations y repetición con la misma Idempotency-Key"
TRIP_OPEN=1
RESERVATION_KEY="$(uuid4)"
post_with_key "/reservations/reservations" "$RESERVATION_KEY" "{\"vehicleId\":\"${VEHICLE}\"}"
assert_created "POST /reservations (${VEHICLE})"
assert_eq "$(json_field status)" "ACTIVE" "reservation status"
RESERVATION="$(json_field reservationId)"
post_with_key "/reservations/reservations" "$RESERVATION_KEY" "{\"vehicleId\":\"${VEHICLE}\"}"
assert_status 200 "POST /reservations repeated with the same Idempotency-Key"
assert_eq "$(json_field reservationId)" "$RESERVATION" "repeated reservationId"
echo "    -> ${RESERVATION} ACTIVE y la repetición devuelve la misma"

echo "6/13 Segunda reserva -> 409 active-reservation-exists"
post_with_key "/reservations/reservations" "$(uuid4)" "{\"vehicleId\":\"${OTHER_VEHICLE}\"}"
assert_problem 409 active-reservation-exists "second POST /reservations"
assert_eq "$(json_field existingReservationId)" "$RESERVATION" "existingReservationId"
echo "    -> 409 (existingReservationId=${RESERVATION})"

echo "7/13 POST /rides con ${RESERVATION} y espera de CONVERTED y de IN_USE (timeout=${POLL_TIMEOUT_SECONDS}s)"
RIDE_REQUESTED=1
post_with_key "/rides/rides" "$(uuid4)" "{\"vehicleId\":\"${VEHICLE}\",\"reservationId\":\"${RESERVATION}\"}"
assert_created "POST /rides"
assert_eq "$(json_field status)" "ACTIVE" "ride status"
RIDE="$(json_field rideId)"
wait_for "/reservations/reservations/${RESERVATION}" "${RESERVATION} to be CONVERTED" has_status CONVERTED
assert_eq "$(json_field rideId)" "$RIDE" "rideId of the converted reservation"
# Si availability recibiera el fin del viaje antes que el inicio, el vehículo se quedaría en uso.
wait_for "/availability/availability/vehicles/${VEHICLE}" "${VEHICLE} to be IN_USE" has_status IN_USE
echo "    -> ${RIDE} ACTIVE, ${RESERVATION} CONVERTED y ${VEHICLE} IN_USE"

echo "8/13 Segundo viaje -> 409 active-ride-exists"
post_with_key "/rides/rides" "$(uuid4)" "{\"vehicleId\":\"${OTHER_VEHICLE}\"}"
assert_problem 409 active-ride-exists "second POST /rides"
assert_eq "$(json_field existingRideId)" "$RIDE" "existingRideId"
echo "    -> 409 (existingRideId=${RIDE})"

echo "9/13 POST /rides/${RIDE}/finish en ${DESTINATION_ZONE}"
post_with_key "/rides/rides/${RIDE}/finish" "$(uuid4)" "{\"destinationZoneId\":\"${DESTINATION_ZONE}\",\"distanceKm\":1.4}"
assert_status 200 "POST /rides/${RIDE}/finish"
assert_eq "$(json_field status)" "FINISHED" "finished ride status"
assert_eq "$(json_field destinationZoneId)" "$DESTINATION_ZONE" "finished ride destinationZoneId"
TRIP_SUMMARY="$(python3 - "$BODY_FILE" <<'PY'
import datetime, json, sys
ride = json.load(open(sys.argv[1], encoding="utf-8"))
instant = lambda field: datetime.datetime.fromisoformat(ride[field].replace("Z", "+00:00"))
elapsed = (instant("finishedAt") - instant("startedAt")).total_seconds()
cost, duration = ride["preliminaryCost"], ride["durationSeconds"]
if cost["currency"] != "EUR" or not cost["amount"] > 0:
    sys.exit(f"Invalid preliminaryCost: {cost}")
if elapsed < 0 or abs(duration - elapsed) > 1:
    sys.exit(f"durationSeconds={duration} does not match startedAt and finishedAt ({elapsed}s)")
print(f"{duration} s, {cost['amount']} {cost['currency']}")
PY
)"
echo "    -> FINISHED (${TRIP_SUMMARY})"

echo "10/13 Esperar a que ${VEHICLE} vuelva a estar AVAILABLE en ${DESTINATION_ZONE} (timeout=${POLL_TIMEOUT_SECONDS}s)"
wait_for "/availability/availability/vehicles/${VEHICLE}" "${VEHICLE} to be AVAILABLE in ${DESTINATION_ZONE}" \
  is_available_in "$DESTINATION_ZONE"
TRIP_OPEN=0
echo "    -> AVAILABLE en ${DESTINATION_ZONE}"

echo "11/13 Esperar los eventos del viaje en el historial (timeout=${POLL_TIMEOUT_SECONDS}s)"
wait_for "/history/history/users/${USER_ID}" "the ride events in history" \
  has_items eventType VehicleReserved RideStarted RideFinished
echo "    -> VehicleReserved, RideStarted y RideFinished"

echo "12/13 POST /incidents con ubicación, lectura por id y en el listado"
# MISSING_VEHICLE no abre ninguna orden de mantenimiento, así que el vehículo no queda bloqueado
post_with_key "/incidents/incidents" "$(uuid4)" \
  "{\"vehicleId\":\"${VEHICLE}\",\"type\":\"MISSING_VEHICLE\",\"description\":\"Smoke test report\",\"location\":{\"lat\":28.0725,\"lon\":-15.4514}}"
assert_created "POST /incidents"
INCIDENT="$(json_field incidentId)"
call GET "/incidents/incidents/${INCIDENT}"
assert_status 200 "GET /incidents/${INCIDENT}"
assert_eq "$(json_field vehicleId)" "$VEHICLE" "incident vehicleId"
assert_eq "$(json_field location.lat)" "28.0725" "incident latitude"
assert_eq "$(json_field location.lon)" "-15.4514" "incident longitude"
wait_for "/incidents/incidents?userId=${USER_ID}&status=OPEN%2CIN_PROGRESS" "${INCIDENT} in the list" \
  has_items incidentId "$INCIDENT"
echo "    -> ${INCIDENT} con su ubicación, también en el listado"

echo "13/13 DELETE /profiles/me, DELETE /auth/me y login -> 401"
call DELETE "/profiles/profiles/me"
assert_status 204 "DELETE /profiles/me"
call DELETE "/identity/auth/me"
assert_status 204 "DELETE /auth/me"
http_call POST "${API_URL}/identity/auth/login" -H "Content-Type: application/json" -H "X-Correlation-Id: $(uuid4)" \
  -d "{\"email\":\"${SMOKE_EMAIL}\",\"password\":\"${SMOKE_PASSWORD}\"}"
assert_problem 401 invalid-credentials "POST /auth/login after the deletion"
echo "    -> 204 + 204 y la cuenta ya no puede entrar"

echo "End-to-end user app flow smoke test PASSED!"
