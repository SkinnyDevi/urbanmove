# Arquitectura de `reservations`, `rides` y `reservation-expiration`

Bloque A. Documentación arquitectónica del flujo transaccional de reservas, viajes y expiración automática de UrbanMove.

* **Contratos REST (OpenAPI 3.1):** [`reservations.yaml`](../contracts/openapi/reservations.yaml) (puerto local `:8093`), [`rides.yaml`](../contracts/openapi/rides.yaml) (puerto local `:8094`), [`availability.yaml`](../contracts/openapi/availability.yaml) (`:8082`) y [`zones.yaml`](../contracts/openapi/zones.yaml) (`:8083`).
* **Contratos de eventos (AsyncAPI 3.0):** [`asyncapi.yaml`](../contracts/asyncapi/asyncapi.yaml) y catálogo en [`docs/contracts/asyncapi/README.md`](../contracts/asyncapi/README.md).
* **Decisiones arquitectónicas relacionadas:** [ADR-001 (Base de datos por servicio)](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-004 (Propiedad del estado del vehículo)](../adr/ADR-004-propiedad-estado-vehiculo.md), [ADR-005 (DynamoDB y outbox)](../adr/ADR-005-dynamodb-y-outbox.md), [ADR-007 (Reservas sin doble reserva)](../adr/ADR-007-reservas-sin-doble-reserva.md), [ADR-009 (Audiencias JWT — Propuesto)](../adr/ADR-009-audiencias-jwt.md) y [`vehicle-state-machine.md`](vehicle-state-machine.md).

---

## 1. Introducción y visión general

El ciclo transaccional de uso de un vehículo eléctrico (bicicleta o patinete) se reparte en **tres piezas independientes del Bloque A**, respetando la arquitectura hexagonal, el aislamiento de datos por servicio ([ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [`AGENTS.md`](../../AGENTS.md) §1.1.2) y el desacoplamiento por eventos sobre el bus SNS + SQS:

| Pieza | Tipo y puerto local | Responsabilidad | Base de datos exclusiva |
|---|---|---|---|
| `reservations` | Microservicio HTTP + consumidor SQS (`:8093`) | Crea, consulta, cancela y expira reservas con ventana de 15 minutos (`RESERVATION_TTL_MINUTES = 15`) y expiración perezosa; evita la doble reserva mediante candados transaccionales y marcador de viaje activo (D2); consume `RideStarted` y `RideFinished` para convertir reservas, mantener el marcador `VEHICLE#<id>#RIDE` y compensar carreras residuales (D4, D5). | `urbanmove-reservations` |
| `rides` | Microservicio HTTP (`:8094`) | Inicia y finaliza viajes (por el dueño o cierre administrativo por `admin`), garantiza un único viaje activo por usuario y por vehículo, valida la zona de destino contra `zones` y calcula duración y coste preliminar con `RidePricingStrategy` (D6). No consume eventos. | `urbanmove-rides` |
| `reservation-expiration` | Función AWS Lambda (EventBridge `rate(1 minute)`) | Dispara cada minuto `POST /reservations/expirations` (`expireReservations`) con token de servicio `svc-reservation-expiration` (rol `admin`) y `RetryPolicy` (D3). Nunca accede directamente a DynamoDB. | Ninguna |

**Control de acceso por ruta y tipo de invocador en `reservations` (mitigación de R2-A1; evolución de `aud` propuesta en [ADR-009](../adr/ADR-009-audiencias-jwt.md)):** los tokens técnicos de servicio (`Caller.Service`, `sub` con prefijo `svc-`) **solo** se aceptan en `POST /reservations/expirations` (rol `admin`). Todas las demás rutas exigen cuentas humanas (`Caller.Human`), devolviendo `403 Forbidden` a cualquier `Caller.Service` (incluyendo `svc-reservation-expiration` con rol `admin`):

| Ruta | `Caller.Human` permitido | `Caller.Service` |
|---|---|---|
| `POST /reservations` | `user` | `403` |
| `POST /reservations/{reservationId}/cancel` | `user` (dueño) | `403` |
| `GET /reservations` | `user` (propias), `admin` | `403` |
| `GET /reservations/{reservationId}` | `user` (dueño), `maintenance`, `admin` | `403` |
| `GET /reservations/vehicles/{vehicleId}/hold` | `user`, `maintenance`, `admin` (`rides` reenvía el JWT humano del cliente) | `403` |
| `POST /reservations/expirations` | `admin` | `admin` (`svc-reservation-expiration`) |

**Control de acceso en `rides` (misma mitigación de R2-A1):** ninguna ruta de `/rides` admite tokens de servicio. Ningún servicio ni Lambda llama a `rides`, así que cualquier `Caller.Service` recibe `403 Forbidden` aunque lleve el rol `admin`; el cierre administrativo de un viaje abandonado exige un `admin` humano. Igual que en `reservations`, el JWT debe incluir `iat` (`401` si falta).

### 1.1. Estados de los agregados (patrón State)

Ambos agregados encapsulan sus invariantes y transiciones legales con el patrón **State** (`sealed interface` con un método por acción que lanza `InvalidStateTransitionError` ante transiciones ilegales, mapeado a `409 /problems/invalid-state-transition`):

* **Agregado `Reservation` (`reservations`):** `ACTIVE → CANCELLED | EXPIRED | CONVERTED`
  * `ACTIVE`: reserva vigente con ventana de 15 minutos (`expiresAt = reservedAt + 15 min`) y **expiración perezosa**: si `expiresAt <= now`, toda lectura consistente la trata como `EXPIRED` (`getVehicleHold` devuelve `held: false`) y cualquier comando (`createReservation`, `cancelReservation`) la expira en línea publicando `ReservationExpired`. Mantiene activos los candados `VEHICLE#<vehicleId>#HOLD` y `USER#<userId>#HOLD` y guarda el `originCorrelationId` de creación. Al crearse registra `VehicleReserved`.
  * `CANCELLED`: cancelada voluntariamente por el dueño (`POST /reservations/{reservationId}/cancel`) o automáticamente por compensación (D5, `reason` con prefijo `SYSTEM_COMPENSATION:`). Libera ambos candados y registra `ReservationCancelled`.
  * `EXPIRED`: caducada por timeout cuando `expiresAt <= now` (por expiración perezosa en comandos, mediante el barrido `POST /reservations/expirations` o al detectar un hold ya vencido en R3b/R4 de `RideStarted`, D3). Conserva `expiredAt = holdExpiresAt` determinista, libera ambos candados y registra `ReservationExpired` con el `originCorrelationId` original de la reserva.
  * `CONVERTED`: convertida en viaje al consumir `RideStarted` desde `reservations-queue` cuando existe un hold activo del propio usuario sobre el mismo vehículo y el evento no es obsoleto (D4). Anota `convertedAt` y `rideId` y libera ambos candados. No emite evento adicional.
* **Agregado `Ride` (`rides`):** `ACTIVE → FINISHED`
  * `ACTIVE` (`ActiveRide` en `rides.yaml`): viaje en curso, sin `preliminaryCost`. Mantiene activos los candados `VEHICLE#<vehicleId>#RIDE` y `USER#<userId>#RIDE`. Al crearse registra `RideStarted` (`reservationId` informado o `null` si se inició sin reserva).
  * `FINISHED` (`FinishedRide` en `rides.yaml`): viaje finalizado (`POST /rides/{rideId}/finish`, por el dueño `user` o por `admin` ante viajes abandonados) en una zona permitida (`destinationZoneId`), con `finishedAt`, `durationSeconds`, `distanceKm` (opcional) y `preliminaryCost` obligatorios. Libera ambos candados y registra `RideFinished`.

La proyección operativa del estado del vehículo (`AVAILABLE`, `RESERVED`, `IN_USE`, `LOW_BATTERY`, `WITHDRAWN`, `RETIRED`) sigue perteneciendo exclusivamente a `availability` ([ADR-004](../adr/ADR-004-propiedad-estado-vehiculo.md), [`vehicle-state-machine.md`](vehicle-state-machine.md)), que es de solo lectura por REST y aplica las transiciones al consumir los eventos publicados por `reservations` y `rides`.

### 1.2. Tablas DynamoDB propias e índices (ADR-001 y ADR-005)

Cada microservicio posee su propia tabla DynamoDB en modo bajo demanda (`PAY_PER_REQUEST`), siguiendo el patrón de tabla única con prefijos en `pk`, índice secundario disperso `gsi1` (`gsi1pk`, `gsi1sk`), índice por usuario `gsi2` (`gsi2pk`, `gsi2sk`), índice diario administrativo `gsi3` (`gsi3pk`, `gsi3sk`, solo en `reservations`) y escritura atómica con `TransactWriteItems` ([`docs/convenciones.md`](../convenciones.md) §8):

#### Tabla `urbanmove-reservations` (dueño exclusivo: `reservations`)

| Prefijo `pk` | Propósito | Condición / TTL | Proyección en `gsi1` (disperso), `gsi2` (por usuario) y `gsi3` (diario admin) |
|---|---|---|---|
| `RESERVATION#<reservationId>` | Agregado `Reservation` (`status`, `version`, `vehicleId`, `vehicleType`, `userId`, `zoneId`, `reservedAt`, **`holdExpiresAt`** en texto ISO-8601 `S` —serializado como `expiresAt` en JSON/eventos—, `originCorrelationId`, campos de cierre). | Lectura por id con `consistentRead(true)`. Bloqueo optimista sobre `version` y `status = ACTIVE`. **Sin atributo numérico `expiresAt` de TTL** (nunca se autoelimina). | `gsi1` (**solo mientras `status == ACTIVE`**): `gsi1pk = "ACTIVE_EXPIRATIONS"` (o `"BROKEN_HOLDS"` si el barrido lo pone en cuarentena), `gsi1sk = "<holdExpiresAt>#<reservationId>"` (al cerrar la reserva se eliminan `gsi1pk`/`gsi1sk`, evitando particiones infinitas). `gsi2` (todas las reservas): `gsi2pk = "USER#<userId>"`, `gsi2sk = "<reservedAt>#<reservationId>"`. `gsi3` (todas las reservas): `gsi3pk = "RESERVATIONS#<yyyy-MM-dd>"` (fecha UTC de `reservedAt`), `gsi3sk = "<reservedAt>#<reservationId>"`. |
| `VEHICLE#<vehicleId>#HOLD` | Candado de unicidad: a lo sumo una reserva `ACTIVE` por vehículo (D2). Guarda `reservationId`, `userId` y **`holdExpiresAt`** (texto ISO-8601 `S`, **sin atributo numérico `expiresAt` de TTL**). | `attribute_not_exists(pk)` en creación; **todo `Delete` condicionado a `reservationId = :reservationId`** (evita borrar un hold nuevo por un barrido tardío). Lectura con `consistentRead(true)` en `getVehicleHold`. | No proyectado. |
| `USER#<userId>#HOLD` | Candado de unicidad: a lo sumo una reserva `ACTIVE` por usuario. Guarda `reservationId`, `vehicleId` y **`holdExpiresAt`** (texto ISO-8601 `S`, **sin atributo numérico `expiresAt` de TTL**). | `attribute_not_exists(pk)` en creación; **todo `Delete` condicionado a `reservationId = :reservationId`**. | No proyectado. |
| `VEHICLE#<vehicleId>#RIDE` | Marcador de viaje activo escrito al consumir `RideStarted` (A1 / ADR-007). Impide crear reservas mientras `availability` va retrasada. Guarda `rideId`, `userId`, `startedAt` y `expiresAt` (TTL defensivo `startedAt + 24 h`). | `Put` condicionado a `attribute_not_exists(pk) OR startedAt < :startedAt` (+ `ConditionCheck` sin `RIDE_ENDED#<rideId>`, omitido si `startedAt + 24 h <= now`); `ConditionCheck attribute_not_exists(pk) OR expiresAt < :nowEpoch` en `createReservation`; `RideFinished` incluye siempre `Delete` condicionado a `attribute_not_exists(pk) OR rideId = :rideId` (reintentando sin `Delete` solo si es de otro viaje). Atributo numérico `expiresAt` (`startedAt + 24 h`, red de seguridad frente a pérdida permanente de `RideFinished`). | No proyectado. |
| `RIDE_ENDED#<rideId>` | Lápida de viaje ya finalizado (tolera que `RideFinished` llegue antes o en paralelo a `RideStarted` en SQS). | `ConditionCheck attribute_not_exists(pk)` en `RideStarted`. Atributo numérico `expiresAt` (TTL DynamoDB de **7 días**, ≥ retención de 4 días de `reservations-dlq`, en epoch seconds). | No proyectado. |
| `IDEMPOTENCY#<key>` | Registro de `Idempotency-Key` (operación, huella de petición y `reservationId` resultante). | `attribute_not_exists(pk)` en la misma transacción. Atributo numérico `expiresAt` (TTL DynamoDB de 24 h, epoch seconds). | No proyectado. |
| `OUTBOX#<eventId>` | Eventos pendientes (`VehicleReserved`, `ReservationCancelled`, `ReservationExpired`) en su envelope JSON cerrado. | Escrito en la misma transacción que el cambio; borrado tras publicar en SNS. | `gsi1pk = "OUTBOX"`, `gsi1sk = "<createdAt>#<eventId>"` (consumido por el relé cada 5 s). |
| `PROCESSED#<eventId>` | Control de consumidor idempotente para `RideStarted` y `RideFinished` recibidos desde `reservations-queue`. | `attribute_not_exists(pk)` en la misma transacción que el efecto. Sin TTL. | No proyectado. |

#### Tabla `urbanmove-rides` (dueño exclusivo: `rides`)

| Prefijo `pk` | Propósito | Condición / TTL | Proyección en `gsi1` (disperso) y `gsi2` (por usuario) |
|---|---|---|---|
| `RIDE#<rideId>` | Agregado `Ride` (`status`, `version`, `vehicleId`, `vehicleType`, `userId`, `reservationId`, `originZoneId`, `destinationZoneId`, `startedAt`, `finishedAt`, `durationSeconds`, `distanceKm`, `preliminaryCost`). | Lectura por id con `consistentRead(true)`. Bloqueo optimista sobre `version` y `status = ACTIVE` al finalizar. Sin TTL. | `gsi1` (**solo mientras `status == ACTIVE`**): `gsi1pk = "STATUS#ACTIVE"`, `gsi1sk = "<startedAt>#<rideId>"` (se retira de `gsi1` al finalizar). `gsi2` (todos los viajes): `gsi2pk = "USER#<userId>"`, `gsi2sk = "<startedAt>#<rideId>"`. |
| `VEHICLE#<vehicleId>#RIDE` | Candado de unicidad: a lo sumo un viaje `ACTIVE` por vehículo. Guarda `rideId`. | `attribute_not_exists(pk)` al iniciar; borrado atómico al finalizar. | No proyectado. |
| `USER#<userId>#RIDE` | Candado de unicidad: a lo sumo un viaje `ACTIVE` por usuario. Guarda `rideId`. | `attribute_not_exists(pk)` al iniciar; borrado atómico al finalizar. | No proyectado. |
| `IDEMPOTENCY#<key>` | Registro de `Idempotency-Key` para `startRide` y `finishRide`. | `attribute_not_exists(pk)` en la misma transacción. TTL de 24 h (epoch seconds). | No proyectado. |
| `OUTBOX#<eventId>` | Eventos pendientes (`RideStarted`, `RideFinished`) en su envelope JSON cerrado. | Escrito en la misma transacción que el cambio; borrado tras publicar en SNS. | `gsi1pk = "OUTBOX"`, `gsi1sk = "<createdAt>#<eventId>"` (relé cada 5 s). |

#### Enrutamiento de consultas sobre índices (`GET /reservations` y `GET /rides`)

| Operación y caso de uso | Índice o clave usada | Notas de consistencia y filtros |
|---|---|---|
| `getReservation`, `getVehicleHold`, `getRide`, lectura previa de `IDEMPOTENCY#` | Clave primaria (`GetItem`) | Siempre `consistentRead(true)`. |
| `expireReservations` (reservas `ACTIVE` vencidas) | `gsi1`: `gsi1pk = "ACTIVE_EXPIRATIONS"` y `gsi1sk <= "<now>#~"` | Consistencia eventual (la cota `~` incluye vencimientos exactos `expiresAt == now`; los rezagados se absorben en el siguiente tick de 1 min o en línea por expiración perezosa). |
| `listReservations` (rol `user`, o `admin` con filtro `userId`) | `gsi2`: `gsi2pk = "USER#<userId>"`, orden inverso (`scanIndexForward = false`) | Paginación directa por usuario sin recorrer reservas ajenas; filtros secundarios (`status`, `vehicleId`, `zoneId`) acotados al propio usuario. Expiración perezosa de lectura: proyecta como `EXPIRED` los ítems `ACTIVE` con `holdExpiresAt <= now` (y los omite si se filtró por `status=ACTIVE`) sin mutar DynamoDB durante el `GET`. |
| `listRides` (rol `user`, o `maintenance`/`admin` con filtro `userId`) | `gsi2`: `gsi2pk = "USER#<userId>"`, orden inverso (`scanIndexForward = false`) | Paginación directa por usuario; filtros secundarios (`status`, `vehicleId`, `originZoneId`, `destinationZoneId`) acotados al usuario. |
| `listReservations` (`admin` con `status=ACTIVE` sin `userId`) | `gsi1` disperso: `gsi1pk = "ACTIVE_EXPIRATIONS"` y `gsi1sk > "<now>#~"`, orden inverso (`scanIndexForward = false`), paginado con `Limit` y `ExclusiveStartKey` | Acotado únicamente a recursos activos vigentes y a un presupuesto máximo de ítems examinados por petición (`500`). Ordenar por `holdExpiresAt` equivale a ordenar por `reservedAt` siempre que `RESERVATION_TTL_MINUTES` no varíe para las reservas activas; el cursor es opaco (`GSI1#<holdExpiresAt>#<reservationId>`). |
| `listRides` (`maintenance`/`admin` con `status=ACTIVE` sin `userId`) | `gsi1` disperso (`STATUS#ACTIVE`) | Acotado únicamente a viajes activos (cardinalidad pequeña). |
| `listReservations` (`admin` históricos globales sin `userId`) | `gsi3` diario: `gsi3pk = "RESERVATIONS#<yyyy-MM-dd>"`, `gsi3sk = "<reservedAt>#<reservationId>"`, recorriendo días UTC hacia atrás con `scanIndexForward = false` | Sin `Scan` de tabla completa. Presupuesto acotado por petición (máx. `500` ítems examinados, máx. `14` días visitados) y ventana histórica configurable `LIST_HISTORY_DAYS` (defecto `90`). Al agotarse el presupuesto devuelve página parcial con `nextCursor` opaco (clave de ordenación o límite de día `DAY#<yyyy-MM-dd>`). Para análisis histórico global a gran escala se usan `history` y `analytics`. |
| `listRides` (`maintenance`/`admin` históricos globales sin `userId`) | `Scan` paginado acotado (uso administrativo; `gsi2` exige `userId`) | Para análisis histórico global o consultas por vehículo/zona a gran escala se usan `history` (`GET /history/events`, `/history/vehicles/{vehicleId}`) y `analytics` (Data Marts), no las tablas transaccionales. |

### 1.3. Cálculo de tarifa: `RidePricingStrategy` (D6)

El coste preliminar del viaje se calcula en `rides` al ejecutar `finishRide` mediante el patrón **Strategy** (`AGENTS.md` §5.4): una interfaz `RidePricingStrategy` que recibe el `VehicleType` y la duración del viaje. Para cambiar de algoritmo se inyecta otra implementación sin tocar el caso de uso (OCP); un `VehicleType` nuevo obliga a definir su tarifa, porque el `switch` de `PerMinutePricingStrategy` es exhaustivo y, sin ella, no compila. El cálculo está exactamente alineado con `tools/synthetic-generator` (`Rules.java`) y el data mart `dm_rides`:

| `VehicleType` | Desbloqueo | Tarifa por minuto | Regla de redondeo | Ejemplo (`rides.yaml`) |
|---|---|---|---|---|
| `BIKE` | `0.50 EUR` | `0.10 EUR/min` | Minutos facturables = `ceil(durationSeconds / 60.0)` (duración medida con el `Clock` del servidor); importe con `BigDecimal` a 2 decimales y `RoundingMode.HALF_UP`, moneda `EUR`. | `740 s` → `13 min` → `0.50 + 13 × 0.10 = 1.80 EUR` |
| `SCOOTER` | `1.00 EUR` | `0.17 EUR/min` | Misma regla (`ceil`, `BigDecimal`, 2 decimales `HALF_UP`, `EUR`). | `1350 s` → `23 min` → `1.00 + 23 × 0.17 = 4.91 EUR` |

### 1.4. Mapa de eventos producidos y consumidos

Todos los eventos usan el envelope cerrado de [`asyncapi.yaml`](../contracts/asyncapi/asyncapi.yaml) (`eventId`, `timestamp`, `source`, `eventType`, `schemaVersion: "1.0.0"`, `correlationId`, `payload`) publicado en el tópico único `SNS urbanmove-domain-events` con el atributo de mensaje `eventType`:

| Evento | `source` | Operación origen | `correlationId` | Consumidores oficiales (`asyncapi.yaml`) |
|---|---|---|---|---|
| `VehicleReserved` | `urbanmove.reservations` | `POST /reservations` (`createReservation`) | De la petición `createReservation` (se guarda como `originCorrelationId`) | `availability`, `history`, `notifications`, `analytics-ingestion` |
| `ReservationCancelled` | `urbanmove.reservations` | `POST /reservations/{reservationId}/cancel` (`cancelReservation`) o compensación D5 (`reason` con prefijo `SYSTEM_COMPENSATION:`) | De `cancelReservation`, o del `RideStarted` causante en compensación (registrando `originCorrelationId` en logs) | `availability`, `history`, `notifications`, `analytics-ingestion` |
| `ReservationExpired` | `urbanmove.reservations` | `POST /reservations/expirations` (`expireReservations`), expiración perezosa en comandos o expiración de hold vencido en R3b/R4 (`RideStarted`) | `originCorrelationId` de la reserva original | `availability`, `history`, `notifications`, `analytics-ingestion` |
| `RideStarted` | `urbanmove.rides` | `POST /rides` (`startRide`) | De la petición `startRide` | `availability`, `reservations`, `history`, `analytics-ingestion` |
| `RideFinished` | `urbanmove.rides` | `POST /rides/{rideId}/finish` (`finishRide`) | De la petición `finishRide` | `availability`, `reservations`, `telemetry`, `history`, `notifications`, `analytics-ingestion` |

### 1.5. Transacciones de `reservations`

Esta sección especifica con precisión a nivel de ítem DynamoDB todas las transacciones de escritura de `services/reservations` sobre la tabla `urbanmove-reservations`, el orden exacto de traducción de `TransactionCanceledException.cancellationReasons()` dentro del adaptador de persistencia (`DynamoReservationWriter`), los pasos ejecutados en transacciones separadas y la demostración de idempotencia y unicidad de claves por transacción.

#### Invariantes transversales de DynamoDB en `urbanmove-reservations`

1. **Restricción de un solo ítem por `TransactWriteItems`:** DynamoDB rechaza con `ValidationException` cualquier transacción que incluya dos operaciones (`Put`, `Update`, `Delete` o `ConditionCheck`) sobre la misma clave primaria `pk`. Por ello, toda expiración en línea previa a un comando (`createReservation`, `cancelReservation`) se ejecuta **siempre en una transacción `TX-EXP` separada** antes de `TX-CREATE` o del `409` de `cancelReservation`, y nunca se mezcla con otra operación sobre el mismo `VEHICLE#<id>#HOLD` o `USER#<id>#HOLD`. (En `TX-RIDE-STARTED`, la rama expirada de R3b/R4 opera sobre ítems completamente disjuntos de `PROCESSED#` y `VEHICLE#RIDE`, por lo que sí puede ejecutarse dentro de la misma `TransactWriteItems` sin repetir ninguna clave.)
2. **Separación estricta entre `holdExpiresAt` (negocio) y `expiresAt` (TTL de DynamoDB):**
   * `holdExpiresAt` es un atributo de tipo texto (`S`) en formato ISO-8601 UTC fijo de 3 milisegundos (`yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`, **nunca** `Instant.toString()`) presente en `RESERVATION#`, `VEHICLE#<id>#HOLD` y `USER#<id>#HOLD`. Estos ítems **nunca** llevan el atributo numérico `expiresAt` (nunca se autoeliminan por TTL; verificado por test de integración).
   * `expiresAt` (tipo numérico `N`, *epoch seconds*) es el atributo TTL de DynamoDB y se escribe **exclusivamente** en `IDEMPOTENCY#<key>` (`now + 24 h`), `RIDE_ENDED#<rideId>` (`now + 7 días`, ≥ retención de 4 días de `reservations-dlq`) y `VEHICLE#<vehicleId>#RIDE` (`startedAt + 24 h` como red de seguridad defensiva frente a la pérdida permanente de `RideFinished`).
3. **Formateo fijo `.SSS` y escritura con `Put` (retirada de `gsi1` al cerrar):** Todos los instantes persistidos en atributos texto (`reservedAt`, `holdExpiresAt`, `startedAt`, `gsi1sk`, `gsi2sk`) y la cota superior del barrido `"<nowIso>#~"` usan el mismo formateador UTC fijo `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'` para garantizar el orden lexicográfico exacto (incluyendo segundos exactos `.000Z`). `RESERVATION#` se escribe mediante `Put` del ítem completo (sustituyendo el `Update` conceptual de ADR-007 y la Secuencia 5 para eliminar atómicamente `gsi1pk`/`gsi1sk` al salir de `ACTIVE` conservando `gsi2pk`/`gsi2sk` y `originCorrelationId`). En todas las expresiones de condición se usa `#status` (nunca `status` sin alias, al ser palabra reservada de DynamoDB).
4. **Idempotencia transaccional (`clientRequestToken`) y reintento acotado ante conflictos:** `DynamoReservationWriter.executeTransaction` asigna un `clientRequestToken` (UUID v4, 36 caracteres) a `TransactWriteItemsRequest`. Si una transacción se confirma en DynamoDB pero se pierde la respuesta de red, el reintento interno del AWS SDK reutiliza la misma petición (y el mismo `clientRequestToken`), evitando falsos `ConditionalCheckFailed` (en `TX-CREATE` devuelve `201 Created` con `Location`, no replay `200`; en `TX-EXP` cuenta la reserva como expirada). Ante `TransactionInProgressException`, se reintenta hasta **3 veces** (espera aleatoria de `20–100 ms`) reutilizando el **mismo** `clientRequestToken` y la misma petición (si la transacción original llega a confirmarse, DynamoDB devuelve éxito idempotente sin duplicar el efecto). Solo tras un `TransactionCanceledException` con `TransactionConflict` y **sin ningún `ConditionalCheckFailed`** se genera un **nuevo** `clientRequestToken` antes de reintentar (si existe algún `ConditionalCheckFailed`, el resultado ya es definitivo y no se reintenta). `IdempotentParameterMismatchException` no se reintenta y se propaga como error. Si los reintentos se agotan:
   * en `TX-CREATE` y `TX-CANCEL` devuelve `ConcurrentConflict` → HTTP **`409 /problems/concurrent-update`**;
   * en `TX-EXP` devuelve `ConcurrentConflict` (omitido con `WARN` en el barrido; en comandos en línea se relee o devuelve `409 /problems/concurrent-update`);
   * en `TX-RIDE-STARTED` y `TX-RIDE-FINISHED` propaga `SdkException` → el consumidor SQS **no hace ACK** para que SQS reintente.
5. **Proyección perezosa sin escritura y `expiredAt` determinista:** `getReservation`, `getVehicleHold` y `listReservations` usan el `Clock` inyectado y consideran vencida toda reserva `ACTIVE` con `holdExpiresAt <= now` (`!now.isBefore(expiresAt)`). Estas lecturas proyectan `EXPIRED` en memoria **sin mutar DynamoDB**. Para que `expiredAt` sea **100 % determinista** entre la proyección previa y el estado persistido (así como en `ReservationExpired.expiredAt`), toda transición a `EXPIRED` (`TX-EXP`, proyección perezosa y rama expirada de R3b/R4) fija **`expiredAt = holdExpiresAt`** (el instante real de vencimiento, no la hora del barrido). En `ExpirationBatchResult`, `processedAt` sí refleja `clock.instant()`.
6. **Huella de `Idempotency-Key` vinculada al usuario:**
   * `CREATE_RESERVATION`: `fingerprint = "<userId>:<vehicleId>"` (un usuario distinto que envíe la misma clave UUID recibe `409 /problems/idempotency-key-reused`).
   * `CANCEL_RESERVATION`: `fingerprint = "<userId>:<reservationId>:<reason-o-vacio>"`.
7. **Separación de capas (ADR-008):** `RideStartedPlan` y `RideStartedEffect` viven en `architecture/ports/out/persistence/` (anidados en `ReservationWriter`); `RideStartedRule` y sus reglas viven en `architecture/usecases/events/`; la construcción de `TransactWriteItems` y la traducción de los índices de `CancellationReasons` a resultados tipados viven exclusivamente en `infrastructure/out/persistence/DynamoReservationWriter`.
8. **Notas de implementación:** los ítems `RESERVATION#<id>` incluyen el atributo discriminador `entityType = "RESERVATION"` para filtrar el `Scan` administrativo global en `listReservations`; además, al calcular `convertedAt` o `cancelledAt` en R3a/R3b/R4 se aplica `max(clock.instant(), active.reservedAt())` para preservar las invariantes de dominio ante ligeras derivas de reloj entre réplicas.

---

#### TX-EXP · Expiración atómica de una reserva `ACTIVE` vencida

Usada en: (a) cada elemento del barrido `POST /reservations/expirations`, (b) expiración en línea en `createReservation` y (c) expiración en línea en `cancelReservation`.

| Índice | Ítem (`pk`) | Operación | Condición (`ConditionExpression`) | Notas |
|---:|---|---|---|---|
| **0** | `RESERVATION#<resId>` | `Put` (`status = EXPIRED`, `version = V + 1`, **`expiredAt = holdExpiresAt`**, sin `gsi1`) | `attribute_exists(pk) AND #status = :active AND version = :expected` | Bloqueo optimista; retira la reserva de `gsi1` (`ACTIVE_EXPIRATIONS`). |
| **1** | `VEHICLE#<vehId>#HOLD` | `Delete` | `attribute_not_exists(pk) OR reservationId = :resId` | Nunca borra un candado de una reserva posterior; si faltaba el `HOLD` por corrupción previa, autorrepara cerrando la reserva en `gsi1`. |
| **2** | `USER#<usrId>#HOLD` | `Delete` | `attribute_not_exists(pk) OR reservationId = :resId` | Nunca borra un candado de una reserva posterior; si faltaba el `HOLD` por corrupción previa, autorrepara cerrando la reserva en `gsi1`. |
| **3** | `OUTBOX#<eventId>` | `Put` (`ReservationExpired` con `expiredAt = holdExpiresAt`, `correlationId = originCorrelationId`) | `attribute_not_exists(pk)` | `gsi1pk = "OUTBOX"`, `gsi1sk = "<occurredAt>#<eventId>"`. |

* **Unicidad de claves:** los 4 prefijos (`RESERVATION#`, `VEHICLE#...#HOLD`, `USER#...#HOLD`, `OUTBOX#`) son siempre disjuntos.
* **Traducción de `CancellationReasons`:**
  * Índice `0` con `ConditionalCheckFailed` → **`AlreadyClosedOrModified`** (la reserva ya fue expirada, cancelada o convertida concurrentemente; log `INFO`).
  * Índice `0` en `None` y fallo en índice `1` o `2` (`ConditionalCheckFailed`) → **`BrokenHoldInvariant`** (la reserva sigue `ACTIVE` pero el `HOLD` apunta a otra reserva distinta; log **`ERROR`** con `reservationId`, `vehicleId`, `userId`, nunca silenciado como `INFO`). *(Si el `HOLD` simplemente faltaba, la condición `attribute_not_exists(pk) OR reservationId = :resId` permite cerrar la reserva en `gsi1` sin atascarla.)*
  * `TransactionConflict` tras agotar 3 reintentos → **`ConcurrentConflict`** (log `WARN`).
  * Índice `3` con `ConditionalCheckFailed` → error inesperado, se relanza.
* **Idempotencia:** la guarda `#status = :active AND version = :expected` garantiza que `TX-EXP` confirma **como máximo una vez** por reserva, encolando como máximo un `OUTBOX#ReservationExpired`.

---

#### TX-CREATE · Creación de reserva (`POST /reservations` · `createReservation`)

**Secuencia exacta de pasos (unificada con ADR-007 y plan D2):**

1. **Lectura consistente de `IDEMPOTENCY#<key>` (siempre primero, antes de cualquier lectura externa):**
   * Si existe y coinciden `operation = "CREATE_RESERVATION"` y `fingerprint = "<userId>:<vehicleId>"` → lee `RESERVATION#<resourceId>` (`consistentRead(true)`), proyecta perezosamente si corresponde y devuelve **`200 OK`** (incluso si la reserva ya es `CONVERTED`, `CANCELLED` o `EXPIRED`, o el vehículo está `IN_USE`).
   * Si existe y difiere `operation` o `fingerprint` → devuelve **`409 /problems/idempotency-key-reused`**.
2. **Pre-expiración en línea de candados vencidos (transacciones `TX-EXP` separadas):**
   * Lee consistentemente `VEHICLE#<vehicleId>#HOLD` y `USER#<userId>#HOLD`.
   * Si `VEHICLE#<vehicleId>#HOLD` tiene `holdExpiresAt <= now`: lee `RESERVATION#<vehHoldResId>` (`consistentRead(true)`); si sigue `ACTIVE` y vencida, ejecuta **`TX-EXP`** y despacha `ReservationExpired`.
   * Si `USER#<userId>#HOLD` existe, apunta a una reserva distinta (`usrHoldResId != vehHoldResId`) y tiene `holdExpiresAt <= now`: lee `RESERVATION#<usrHoldResId>` (`consistentRead(true)`); si sigue `ACTIVE` y vencida, ejecuta **`TX-EXP`** y despacha `ReservationExpired`.
   * *Por qué en transacciones separadas y alcance real de la ventana:* separar `TX-EXP` evita dos operaciones sobre el mismo `HOLD` en una sola `TransactWriteItems` y despacha `ReservationExpired` antes de consultar `availability`, reduciendo la ventana de espera de hasta 60 s (próximo barrido) a los milisegundos de propagación SNS→SQS hacia `availability`. Si el proceso cae entre `TX-EXP` y `TX-CREATE`, la reserva vencida queda limpiamente `EXPIRED` con su outbox persistido y `IDEMPOTENCY#<key>` intacto para que el cliente reintente.
3. **Consulta síncrona a `availability` (`GET /availability/vehicles/{vehicleId}`):**
   * Reenvía `Authorization` y `X-Correlation-Id` vía `RequestContextHolder`, usando `sendAsync(...).get(attemptTimeout)` (el plazo cubre también la lectura completa del cuerpo y, al vencer, se cancela el `CompletableFuture` todavía pendiente para cerrar la conexión) con timeout por intento de `3 s`, **plazo total acotado de `5 s`** (`HttpAvailabilityCatalog.DEFAULT_TOTAL_DEADLINE`, comprobado antes de cada reintento y de cada espera) y hasta `3` intentos con *backoff* exponencial y *jitter* solo ante fallos transitorios (`IOException` / `HttpTimeoutException`, `429`, `5xx`).
   * Exige estrictamente `status == AVAILABLE` (nunca acepta `RESERVED` porque `availability` es dueño de `batteryLow` y el orden estándar de SQS podría entregar `VehicleReserved` antes que `ReservationExpired`): `404` → `404 /problems/not-found`; reintentos agotados o `4xx` inesperado → `503 /problems/dependency-unavailable`; `status != AVAILABLE` (incluido `RESERVED` durante los milisegundos de propagación tras `TX-EXP`) → `409 /problems/vehicle-not-available` (`vehicleId`, `currentState`).
4. **Transacción atómica `TX-CREATE` (6 ítems, todos de clave primaria disjunta):**

| Índice | Ítem (`pk`) | Operación | Condición (`ConditionExpression`) | Notas |
|---:|---|---|---|---|
| **0** | `RESERVATION#<resId>` | `Put` (`ACTIVE`, `version = 1`, `holdExpiresAt = now + ttl`, `gsi1`, `gsi2`, `originCorrelationId`) | `attribute_not_exists(pk)` | Sin atributo numérico `expiresAt` de TTL. |
| **1** | `VEHICLE#<vehId>#HOLD` | `Put` (`reservationId`, `userId`, `holdExpiresAt`) | `attribute_not_exists(pk)` | Candado de vehículo (sin TTL). |
| **2** | `USER#<usrId>#HOLD` | `Put` (`reservationId`, `vehicleId`, `holdExpiresAt`) | `attribute_not_exists(pk)` | Candado de usuario (sin TTL). |
| **3** | `VEHICLE#<vehId>#RIDE` | `ConditionCheck` | `attribute_not_exists(pk) OR expiresAt < :nowEpoch` | Guarda síncrona contra carrera 5B (viaje activo conocido por `RideStarted`; ignora marcadores cuyo TTL `startedAt + 24 h` ya venció aunque DynamoDB tarde hasta 48 h en purgarlos). |
| **4** | `IDEMPOTENCY#<key>` | `Put` (`operation`, `fingerprint`, `resourceId`, `expiresAt = now + 24h`) | `attribute_not_exists(pk)` | TTL numérico de 24 h. |
| **5** | `OUTBOX#<eventId>` | `Put` (`VehicleReserved`, `correlationId = requestCorrelationId`) | `attribute_not_exists(pk)` | `gsi1pk = "OUTBOX"`. |

* **Traducción de `CancellationReasons` (en este orden estricto de prioridad; cualquier `ConditionalCheckFailed` se evalúa siempre antes que `TransactionConflict`):**
  1. **Índice `4` (`IDEMPOTENCY#`)** → `IdempotencyKeyConflict` *(antes que los candados para que dos peticiones idénticas simultáneas resuelvan a `200 OK`)*. Relee `IDEMPOTENCY#<key>` consistentemente y devuelve `200 OK` o `409 /problems/idempotency-key-reused`.
  2. **Índice `3` (`VEHICLE#<vehId>#RIDE`)** → `VehicleInUseConflict` → `409 /problems/vehicle-not-available` (`currentState = IN_USE`, carrera 5B).
  3. **Índice `1` (`VEHICLE#<vehId>#HOLD`)** → `VehicleHoldConflict`. Relee consistentemente `VEHICLE#<vehId>#HOLD`:
     * si **no existe** (desapareció entre el fallo y la lectura): reintenta `TX-CREATE` si queda presupuesto (máx. 1 reintento acotado), o devuelve `409 /problems/concurrent-update` si se agotó (nunca afirma `RESERVED`);
     * si existe y **ya venció** (`holdExpiresAt <= now`): ejecuta `TX-EXP` + dispatch y reintenta `TX-CREATE` si queda presupuesto, o devuelve `409 /problems/concurrent-update` si se agotó (nunca devuelve `RESERVED` por un hold vencido);
     * en caso contrario (vigente) → devuelve `409 /problems/vehicle-not-available` (`currentState = RESERVED`).
  4. **Índice `2` (`USER#<usrId>#HOLD`)** → `UserHoldConflict`. Relee consistentemente `USER#<usrId>#HOLD`:
     * si **no existe**: reintenta `TX-CREATE` si queda presupuesto (máx. 1 reintento acotado), o devuelve `409 /problems/concurrent-update` si se agotó;
     * si existe y **ya venció** (`holdExpiresAt <= now`): ejecuta `TX-EXP` + dispatch y reintenta `TX-CREATE` si queda presupuesto, o devuelve `409 /problems/concurrent-update` si se agotó (nunca devuelve el `existingReservationId` de una reserva vencida);
     * si sigue vigente → `409 /problems/active-reservation-exists` con `existingReservationId = hold.reservationId`.
  5. **`TransactionConflict` tras 3 reintentos** (sin `ConditionalCheckFailed` en índices 4/3/1/2) → `ConcurrentConflict`. Antes de contestar `409 /problems/concurrent-update`, el caso de uso relee consistentemente `IDEMPOTENCY#<key>`, `VEHICLE#<vehId>#RIDE`, `VEHICLE#<vehId>#HOLD` y `USER#<usrId>#HOLD` en ese mismo orden (cumpliendo §4: la petición repetida de la Carrera 4 recibe `200 OK` y las perdedoras de la Carrera 1 reciben `409 /problems/vehicle-not-available`).
  6. **Índices `0` o `5`** → fallo inesperado, se relanza.

---

#### TX-CANCEL · Cancelación voluntaria (`POST /reservations/{reservationId}/cancel` · `cancelReservation`)

1. **Lectura consistente de `IDEMPOTENCY#<key>` (siempre primero):**
   * Coincide `operation = "CANCEL_RESERVATION"` y `fingerprint = "<userId>:<resId>:<reason>"` → lee `RESERVATION#<resId>` (`consistentRead(true)`) y devuelve **`200 OK`**.
   * Difiere → **`409 /problems/idempotency-key-reused`**.
2. **Validación de pertenencia y estado:**
   * Lee `RESERVATION#<resId>` (`consistentRead(true)`): `404` si no existe; `403` si `sub != reservation.userId` (comprobado antes del estado).
   * Si no está `ACTIVE` → `409 /problems/invalid-state-transition` (`currentState`, `action = "CANCEL"`).
   * **Si está `ACTIVE` pero `holdExpiresAt <= now`:** ejecuta **`TX-EXP`** (transacción separada, `expiredAt = holdExpiresAt`) y despacha `ReservationExpired` con `originCorrelationId`. Si `TX-EXP` confirma → `409 /problems/invalid-state-transition` (`currentState = "EXPIRED"`, `action = "CANCEL"`). Si `TX-EXP` no confirma (`AlreadyClosedOrModified` o `ConcurrentConflict`), relee la reserva consistentemente y devuelve `409 /problems/invalid-state-transition` con el estado terminal observado (`EXPIRED`, `CANCELLED` o `CONVERTED`), o `409 /problems/concurrent-update` si siguió `ACTIVE`. No se escribe `IDEMPOTENCY#<key>` en respuestas `409`.
3. **Transacción atómica `TX-CANCEL` (5 ítems, todos de clave primaria disjunta):**

| Índice | Ítem (`pk`) | Operación | Condición (`ConditionExpression`) | Notas |
|---:|---|---|---|---|
| **0** | `RESERVATION#<resId>` | `Put` (`CANCELLED`, `version = V + 1`, `cancelledAt = now`, `cancellationReason?`, sin `gsi1`) | `attribute_exists(pk) AND #status = :active AND version = :expected AND holdExpiresAt > :now` | Bloqueo optimista + guarda temporal exacta (formato `.SSS`): impide cancelar ni 1 ms tras el vencimiento. |
| **1** | `VEHICLE#<vehId>#HOLD` | `Delete` | `attribute_not_exists(pk) OR reservationId = :resId` | Liberación condicional segura; nunca borra un candado posterior y evita atascos si faltaba el `HOLD`. |
| **2** | `USER#<usrId>#HOLD` | `Delete` | `attribute_not_exists(pk) OR reservationId = :resId` | Liberación condicional segura; nunca borra un candado posterior y evita atascos si faltaba el `HOLD`. |
| **3** | `IDEMPOTENCY#<key>` | `Put` (`operation`, `fingerprint`, `resourceId`, `expiresAt = now + 24h`) | `attribute_not_exists(pk)` | TTL numérico de 24 h. |
| **4** | `OUTBOX#<eventId>` | `Put` (`ReservationCancelled`, `correlationId = requestCorrelationId`) | `attribute_not_exists(pk)` | `reason` validado sin prefijo `SYSTEM_COMPENSATION:`. |

* **Traducción de `CancellationReasons` (en este orden de prioridad):**
  1. **Índice `3` (`IDEMPOTENCY#`)** → `IdempotencyKeyConflict` → relectura consistente de `IDEMPOTENCY#<key>`: `200 OK` si coincide la huella o `409 /problems/idempotency-key-reused`.
  2. **Índice `0`, `1` o `2`** → `StateOrVersionConflict`. El caso de uso relee consistentemente `RESERVATION#<resId>`:
     * si ahora es `EXPIRED`, `CANCELLED` o `CONVERTED` → devuelve **`409 /problems/invalid-state-transition`** con el estado real observado y `action = "CANCEL"`;
     * si sigue `ACTIVE` pero ya alcanzó `holdExpiresAt <= now` (falló `holdExpiresAt > :now`) → ejecuta `TX-EXP` en línea + dispatch y devuelve `409 /problems/invalid-state-transition` (`currentState = "EXPIRED"`, `action = "CANCEL"`);
     * en otro caso (o `TransactionConflict` agotado) → devuelve `409 /problems/concurrent-update`.
  3. **Índice `4`** → fallo inesperado, se relanza.

---

#### Barrido periódico (`POST /reservations/expirations` · `expireReservations`)

1. Recorre `gsi1` con `gsi1pk = "ACTIVE_EXPIRATIONS"` y `gsi1sk <= "<nowIso>#~"` (cota inclusiva con formateador fijo `.SSS`: `holdExpiresAt == now` queda incluido), avanzando con `ExclusiveStartKey` si algunos candidatos se omiten, con **tres cotas de parada** y timeouts cortos vía `overrideConfiguration` para garantizar matemáticamente una respuesta **siempre por debajo de `3 s`** (`HTTP_TIMEOUT` de la Lambda):
   * haber expirado `maxBatchSize` reservas;
   * haber examinado `maxBatchSize * 3` candidatos;
   * **presupuesto de tiempo del servidor (`deadline = 2500 ms`)** comprobando **`deadline - peor_caso_por_operación`** antes de iniciar cada página (`SWEEP_QUERY_TIMEOUT = 400 ms`) y cada candidato (`SWEEP_TX_TIMEOUT = 500 ms` sin reintentos de conflicto + `max(SWEEP_QUARANTINE_TIMEOUT = 300 ms, SWEEP_DISPATCH_TIMEOUT = 300 ms)` = `800 ms` máx. por candidato). En el peor caso absoluto el servidor responde en `<= 2500 ms < 3000 ms`, dejando `500 ms` de margen para red y serialización HTTP sin que la Lambda corte ni solape barridos sobre la cabeza de `gsi1`.
   * `hasMore = true` si quedaron páginas o candidatos pendientes en `gsi1` al alcanzar cualquiera de las tres cotas.
2. Para cada reserva candidata `Active` con `!now.isBefore(active.expiresAt())`, ejecuta `expireForSweep` (una **`TX-EXP`** independiente con `expiredAt = holdExpiresAt`, **0 reintentos** de conflicto y `apiCallTimeout = 500 ms`):
   * `Expired` → despacha `OUTBOX#ReservationExpired` en modo best-effort acotado (`3 × 100 ms = 300 ms` máx.; el relé de 5 s garantiza entrega si SNS va lento) con `originCorrelationId` y añade `reservationId` a `reservationIds`.
   * `AlreadyClosedOrModified` → log `INFO`, se omite y continúa.
   * `ConcurrentConflict` (incluyendo `TransactionConflict`, `TransactionInProgress` o timeout de 500 ms) → log `WARN`, se omite sin reintentar y el siguiente tick lo recoge.
   * `BrokenHoldInvariant` (índice 0 en `None` y fallo en 1 o 2 porque el `HOLD` apunta a otra reserva) → mueve el ítem de la reserva a la partición de cuarentena **`gsi1pk = "BROKEN_HOLDS"`** mediante `UpdateItem` condicional (`#status = ACTIVE AND version = :expected`, timeout `300 ms`), manteniendo `status = ACTIVE`, sin emitir evento ni tocar los `HOLD`, y registra log **`ERROR`** con `reservationId`, `vehicleId` y `userId` (desatascando la cabeza de `gsi1` incluso si hay ≥ 150 candidatos corruptos; procedimiento de reparación manual en §5.4). *(Si el `HOLD` simplemente faltaba, `attribute_not_exists(pk) OR reservationId = :resId` cierra la reserva directamente.)*
3. Además, en la Lambda `reservation-expiration`, si una respuesta devuelve `expiredCount == 0` con `hasMore == true`, la Lambda registra `ERROR` (`alert=EXPIRATION_ZERO_PROGRESS`) y detiene el bucle en lugar de girar hasta agotar `safetyMargin`.
4. **Cota exacta y residuo documentado frente a `RideStarted` tardío (A2 / N4):** El barrido aplica estrictamente `holdExpiresAt <= now` según `reservations.yaml` (`gsi1sk <= "<now>#~"`) sin introducir ningún margen de gracia ni ventana muerta no contemplada en los contratos. Si `startRide` valida justo antes de `holdExpiresAt` y `RideStarted` llega tras el barrido, la reserva pasa a `EXPIRED`, `availability` mantiene `IN_USE` (`IN_USE → releaseReservation` es ilegal: el viaje físico nunca se interrumpe) y R5 registra `WARN` (Carrera 6 en §4).

---

#### TX-RIDE-STARTED · Consumo de `RideStarted` (reglas componibles R1–R5 + guardas de serialización)

Al recibir `RideStarted(eventId, rideId, vehicleId, vehicleType, userId, reservationId?, originZoneId, startedAt, correlationId)` desde `reservations-queue`:

1. **Comprobación rápida de idempotencia:** lectura consistente `PROCESSED#<eventId>`. Si existe → `Duplicate` (log `INFO "Duplicate event ignored"` + ACK).
2. **Guarda de horizonte temporal (redrives antiguos > 7 días, C1):** si `now.minus(Duration.ofDays(7)).isAfter(event.startedAt())` (el evento superó el TTL de 7 días de las lápidas `RIDE_ENDED#`), se trata únicamente como auditoría: registra `WARN` (`"Stale RideStarted older than 7d horizon ignored"`) y escribe solo `PROCESSED#<eventId>` (sin tocar `VEHICLE#RIDE` ni ningún `HOLD`).
3. **Lecturas consistentes del contexto (`consistentRead(true)`):**
   * `RIDE_ENDED#<rideId>` (si existe, aporta `finishedAt`);
   * `VEHICLE#<vehicleId>#RIDE` (si existe un viaje distinto con `startedAt >= event.startedAt`, el evento queda marcado como obsoleto respecto a reservas posteriores);
   * `VEHICLE#<vehicleId>#HOLD` y, si existe, `RESERVATION#<vehHold.reservationId>`;
   * `USER#<userId>#HOLD` y, si existe con `reservationId` distinto al anterior, `RESERVATION#<usrHold.reservationId>`;
   * si `event.reservationId != null` y no coincide con ninguna reserva ya cargada, `RESERVATION#<event.reservationId>` (para auditoría R5).
4. **Criterio de solape temporal contra eventos tardíos / redrive de DLQ (C1, N1, N2 y M1):**
   Una reserva `R` solo se considera afectada por este `RideStarted` si el evento **no** es obsoleto respecto a `R`:
   * Si existe `RIDE_ENDED#<rideId>` con `finishedAt <= R.reservedAt` → `R` se creó **después** de terminar este viaje: **se omite** R3a/R3b/R4 para `R` con log `WARN` (`"Stale RideStarted ignored for reservation created after ride finished"`).
   * Si existe un marcador `VEHICLE#<vehicleId>#RIDE` de otro viaje más reciente (`existing.rideId != rideId && !existing.startedAt.isBefore(event.startedAt)`) → el evento pertenece a un viaje ya superado: **se omiten** R2, R3a, R3b y R4 con log `WARN`.
   * **Cotas temporales en R3a (`reservedAt <= startedAt + 30 s`, N1) y R4 (`reservedAt <= startedAt + 5 s`, N2/P3):** una reserva propia sobre `vehicleId` (R3a) solo corresponde a este viaje si existía al arrancar (`Δ_R3a = 30 s` para cubrir latencia máxima de `startRide` + desfase de relojes); una reserva propia sobre otro vehículo `V1` (R4) ya existía antes de `startRide`, por lo que basta la tolerancia al desfase de relojes (`Δ_R4 = 5 s`). Si se supera la cota, la regla se omite con log `WARN`: así (a) un redrive desordenado de DLQ en el que `RideStarted` se procese antes que `RideFinished` no convierte una reserva posterior del mismo usuario dejando `availability` en `RESERVED` para siempre (N1), y (b) una reserva nueva que el usuario haga en `V1` mientras ya circula en `V2` no se cancela según el orden de llegada (N2/P3). *(En R3b no se aplica esa cota porque en la carrera 5B otro usuario A puede reservar en cualquier instante durante un retraso de cola; un redrive desordenado con ambos eventos en DLQ queda como residuo acotado y documentado en §5.2.)*
   * *Nota sobre desfase de relojes (M1d):* `holdExpiresAt` proviene del reloj de `reservations` y `startedAt` del reloj de `rides`; un pequeño desfase entre contenedores solo puede desplazar la clasificación en el límite (`EXPIRED` vs `SYSTEM_COMPENSATION`) pero nunca rompe la unicidad de candados ni la convergencia de `availability`.
   * *Asimetría deliberada en R3a (M1c):* cuando `R` es del propio usuario sobre `vehicleId` y cumple C1/N1 (`reservedAt <= startedAt + 30 s`), R3a la convierte a `CONVERTED` aunque `holdExpiresAt <= now` por retraso de entrega en SQS, porque `rides` ya la validó antes de iniciar el viaje.
5. **Evaluación componible de reglas (`List<RideStartedRule>`, Strategy / OCP, sin `if/else` excluyente sobre `reservationId`):** todas las reglas evalúan el contexto y producen efectos tipados (`ReservationWriter.RideStartedEffect`) que `DynamoReservationWriter` ensambla en una única `TX-RIDE-STARTED`:

| Regla / Guarda | Condición de activación | Ítems añadidos por `DynamoReservationWriter` a `TX-RIDE-STARTED` |
|---|---|---|
| **R1 · Idempotencia** | Siempre (índice **0** fijo) | `Put PROCESSED#<eventId>` (`attribute_not_exists(pk)`). Sin TTL. |
| **R2 · Marcador de viaje activo (5B)** | `includeActiveRideMarker == true`, `startedAt + 24 h > now` (N5), no existe `RIDE_ENDED#<rideId>` y no hay marcador más reciente | `Put VEHICLE#<vehicleId>#RIDE` (`rideId`, `userId`, `startedAt`, `expiresAt = startedAt + 24 h`, cond `attribute_not_exists(pk) OR startedAt < :startedAt`) + `ConditionCheck RIDE_ENDED#<rideId>` (`attribute_not_exists(pk)`). |
| **R3a · Conversión de hold propio en `vehicleId`** | `VEHICLE#<vehicleId>#HOLD` pertenece a `userId`, `RESERVATION#<R_v>` está `ACTIVE`, supera el filtro C1 y `R_v.reservedAt <= startedAt + 30 s` (N1) | `Put RESERVATION#<R_v>` (`CONVERTED`, `version = V + 1`, `convertedAt = now`, `rideId`, sin `gsi1`, cond `attribute_exists(pk) AND #status = :active AND version = :expected`), `Delete VEHICLE#<vehicleId>#HOLD` (`attribute_not_exists(pk) OR reservationId = :Rv`), `Delete USER#<userId>#HOLD` (`attribute_not_exists(pk) OR reservationId = :Rv`). Sin evento adicional. |
| **R3b · Hold ajeno en `vehicleId` (5A)** | `VEHICLE#<vehicleId>#HOLD` pertenece a `usrA != userId`, `RESERVATION#<R_a>` está `ACTIVE` y supera el filtro C1 | Si `R_a.holdExpiresAt > startedAt` (solape real, carrera 5A): `Put RESERVATION#<R_a>` (`CANCELLED`, `version = V_a + 1`, `cancelledAt = now`, `cancellationReason = "SYSTEM_COMPENSATION: vehicle taken by concurrent ride <rideId>"`, sin `gsi1`, cond `attribute_exists(pk) AND #status = :active AND version = :expected`), ambos `Delete` condicionados (`attribute_not_exists(pk) OR reservationId = :Ra`) y `Put OUTBOX#<evtA>` (`ReservationCancelled`, `correlationId = event.correlationId`). <br>Si `R_a.holdExpiresAt <= startedAt` (ya vencida antes del viaje): `Put RESERVATION#<R_a>` (`EXPIRED`, `version = V_a + 1`, `expiredAt = holdExpiresAt`, sin `gsi1`, cond `attribute_exists(pk) AND #status = :active AND version = :expected`), ambos `Delete` condicionados (`attribute_not_exists(pk) OR reservationId = :Ra`) y `Put OUTBOX#<evtA>` (`ReservationExpired`, `correlationId = R_a.originCorrelationId`). |
| **R4 · Hold propio en otro vehículo `V1`** | `USER#<userId>#HOLD` apunta a `V1 != vehicleId`, `RESERVATION#<R_u>` está `ACTIVE`, **no** se activó R3a, supera el filtro C1 y `R_u.reservedAt <= startedAt + 5 s` (N2/P3) | Si `R_u.holdExpiresAt > startedAt`: `Put RESERVATION#<R_u>` (`CANCELLED`, `cancellationReason = "SYSTEM_COMPENSATION: user started ride <rideId> on another vehicle"`, sin `gsi1`, cond `attribute_exists(pk) AND #status = :active AND version = :expected`), ambos `Delete` condicionados (`attribute_not_exists(pk) OR reservationId = :Ru`) y `Put OUTBOX#<evtU>` (`ReservationCancelled`, `correlationId = event.correlationId`). <br>Si `R_u.holdExpiresAt <= startedAt`: `Put RESERVATION#<R_u>` (`EXPIRED`, `expiredAt = holdExpiresAt`, sin `gsi1`, cond `attribute_exists(pk) AND #status = :active AND version = :expected`), ambos `Delete` condicionados (`attribute_not_exists(pk) OR reservationId = :Ru`) y `Put OUTBOX#<evtU>` (`ReservationExpired`, `correlationId = R_u.originCorrelationId`). |
| **Guarda de serialización `VEHICLE#HOLD` (A1)** | Evento no obsoleto (ni >7d, ni `RIDE_ENDED#`, ni marcador más reciente) y la lectura previa vio **`vehicleHold` ausente** | `ConditionCheck VEHICLE#<vehicleId>#HOLD` (`attribute_not_exists(pk)`). Serializa `TX-RIDE-STARTED` frente a una `TX-CREATE` concurrente en la ventana entre lectura y commit. *(No se añade guarda sobre `USER#HOLD`, N2.)* |
| **R5 · Auditoría de `reservationId` ya cerrado** | `event.reservationId != null`, no coincidió con R3a, y su reserva ya estaba `EXPIRED` o `CANCELLED` (o no corresponde) | Sin escrituras en DynamoDB; registra log `WARN` (`"RideStarted referenced a closed reservation"`). Nunca inhibe R2, R3b ni R4. |

* **Demostración de unicidad de `pk` en `TX-RIDE-STARTED` (máximo 11 ítems; con guarda A1, máximo 8 ítems):**
  * R3a y R3b son mutuamente excluyentes (`vehicleHold.userId == userId` vs `!= userId`).
  * La guarda `ConditionCheck VEHICLE#<vehicleId>#HOLD` solo se añade cuando `vehicleHold` está ausente (ninguna de R3a/R3b se activó).
  * En el caso máximo R1 + R2 + R3b + R4 (11 ítems): `VEHICLE#<V2>#RIDE`, `VEHICLE#<V2>#HOLD`, `VEHICLE#<V1>#HOLD` (`V1 != V2`), `USER#<usrA>#HOLD`, `USER#<usrB>#HOLD` (`usrA != usrB`), `RESERVATION#<R_a>`, `RESERVATION#<R_b>`, `OUTBOX#<evtA>`, `OUTBOX#<evtB>`, `PROCESSED#` y `RIDE_ENDED#` son **100 % disjuntos**.
* **Traducción tipada de `CancellationReasons` (dentro de `DynamoReservationWriter`, devolviendo `ReservationWriter.RideStartedWriteOutcome`, N8) y reintentos idempotentes:**
  1. **Índice `0` (`PROCESSED#<eventId>`)** → `ReservationWriter.RideStartedWriteOutcome.Duplicate` (traducido por el caso de uso a `ApplyRideStarted.Result.Duplicate`, log `INFO "Duplicate event ignored"` + ACK).
  2. **Índices de R2 (`VEHICLE#<vehicleId>#RIDE` o `RIDE_ENDED#<rideId>`)** (sin fallo en índice 0) → `ReservationWriter.RideStartedWriteOutcome.ActiveRideMarkerConflict`. El caso de uso relee todo el contexto (comprobando si apareció `RIDE_ENDED#` con `finishedAt <= reservedAt` o un marcador más reciente por C1) y reejecuta con `includeActiveRideMarker = false`, sin abortar conversiones/compensaciones legítimas ni enviar a DLQ.
  3. **Índices de R3a, R3b, R4 o de la guarda A1 (`VEHICLE#HOLD`)** (sin fallo en índice 0) → `ReservationWriter.RideStartedWriteOutcome.HoldStateConflict`. Como `TX-RIDE-STARTED` es todo-o-nada (incluye `PROCESSED#<eventId>`), no se ha confirmado ningún efecto parcial: el caso de uso relee todo el contexto consistentemente y reintenta dentro de un presupuesto total de **6 intentos** (`ApplyRideStartedUseCase.MAX_ATTEMPTS = 6`), repartidos en **1 intento inicial + hasta 5 reintentos** (como máximo **1 reintento** por `ActiveRideMarkerConflict`, que pone `includeActiveRideMarker = false` de forma definitiva para el resto del bucle, más hasta **4 reintentos** por `HoldStateConflict`, o hasta **5 reintentos** por `HoldStateConflict` si R2 no entra en conflicto). Si persiste la contención extrema, lanza excepción sin ACK para que SQS reintente sin duplicar efectos.
* **Despacho tras commit:** una vez confirmada `TX-RIDE-STARTED`, el caso de uso despacha inmediatamente los eventos `OUTBOX#` encolados (0, 1 o 2 eventos).

---

#### TX-RIDE-FINISHED · Consumo de `RideFinished`

Al recibir `RideFinished(eventId, rideId, vehicleId, ..., finishedAt, correlationId)` desde `reservations-queue`:

1. **Comprobación rápida de idempotencia:** lectura consistente `PROCESSED#<eventId>`. Si existe → `Duplicate` (log `INFO "Duplicate event ignored"` + ACK).
2. **Transacción principal `TX-RIDE-FINISHED-FULL` (3 ítems, siempre incluyendo el `Delete` condicional del marcador):**

| Índice | Ítem (`pk`) | Operación | Condición (`ConditionExpression`) | Notas |
|---:|---|---|---|---|
| **0** | `PROCESSED#<eventId>` | `Put` (`eventId`, `eventType = "RideFinished"`, `processedAt = now`) | `attribute_not_exists(pk)` | Sin TTL. |
| **1** | `RIDE_ENDED#<rideId>` | `Put` (`rideId`, `vehicleId`, `finishedAt`, `expiresAt = now + 7d`) | *(incondicional)* | TTL numérico de 7 días (≥ retención 4 d de `reservations-dlq`). |
| **2** | `VEHICLE#<vehicleId>#RIDE` | `Delete` | `attribute_not_exists(pk) OR rideId = :rideId` | Incluido siempre para serializar frente a `RideStarted` concurrente. |

* **Traducción de `CancellationReasons`:**
  1. **Índice `0` (`PROCESSED#<eventId>`)** → `Duplicate` (log `INFO "Duplicate event ignored"` + ACK).
  2. **Índice `2` (`VEHICLE#<vehicleId>#RIDE`)** (sin fallo en índice 0) → el marcador pertenece a otro viaje distinto (`rideId != :rideId`). Ejecuta la transacción de respaldo **`TX-RIDE-FINISHED-TOMBSTONE`** (2 ítems: índice `0` `Put PROCESSED#<eventId>` con `attribute_not_exists(pk)`, índice `1` `Put RIDE_ENDED#<rideId>` con TTL 7 días), dejando intacto el marcador del otro viaje y devolviendo `MarkerOwnedByOtherRide` (la transacción principal devuelve `MarkerReleasedOrAbsent`, sin afirmar si el marcador existía previamente). Si en el respaldo falla el índice 0 → `Duplicate`.
* **Garantía frente a 2 réplicas concurrentes (`RideStarted` y `RideFinished` del mismo `rideId` a la vez):** ambas transacciones operan sobre `VEHICLE#<vehicleId>#RIDE` y `RIDE_ENDED#<rideId>`, por lo que DynamoDB las serializa. Si confirma primero `RideStarted`, `RideFinished` borra el marcador porque `rideId = :rideId`. Si confirma primero `RideFinished`, escribe `RIDE_ENDED#<rideId>` y `RideStarted` falla su `ConditionCheck` en R2 y reintenta sin escribir el marcador. En ambos órdenes el resultado final tiene cero marcadores huérfanos.

---

### 1.6. Transacciones de `rides`

`DynamoRideWriter` escribe cada comando en una única `TransactWriteItems` sobre `urbanmove-rides` y aplica la misma política de `clientRequestToken` y reintentos que `reservations` (sección 1.5, invariante 4): `TransactionInProgressException` se reintenta con el **mismo** token, un `TransactionConflict` puro con un token **nuevo** (hasta 3 veces, espera de `20–100 ms`) y cualquier `ConditionalCheckFailed` es definitivo y no se reintenta.

| Índice | `TX-START` (`startRide`) | `TX-FINISH` (`finishRide`) |
|---:|---|---|
| **0** | `Put RIDE#<rideId>` · `attribute_not_exists(pk)` | `Put RIDE#<rideId>` · `status = ACTIVE AND version = :expected` |
| **1** | `Put VEHICLE#<vehicleId>#RIDE` · `attribute_not_exists(pk)` | `Delete VEHICLE#<vehicleId>#RIDE` · `attribute_not_exists(pk) OR rideId = :rideId` |
| **2** | `Put USER#<userId>#RIDE` · `attribute_not_exists(pk)` | `Delete USER#<userId>#RIDE` · `attribute_not_exists(pk) OR rideId = :rideId` |
| **3** | `Put IDEMPOTENCY#<key>` · `attribute_not_exists(pk)` (TTL 24 h) | `Put IDEMPOTENCY#<key>` · `attribute_not_exists(pk)` (TTL 24 h) |
| **4** | `Put OUTBOX#<eventId>` (`RideStarted`) | `Put OUTBOX#<eventId>` (`RideFinished`) |

* **Prioridad de `CancellationReasons`** (cualquier `ConditionalCheckFailed` antes que `TransactionConflict`):
  * `TX-START`: índice `3` → `IdempotencyKeyConflict`; `1` → `VehicleRideConflict`; `2` → `UserRideConflict`.
  * `TX-FINISH`: índice `3` → `IdempotencyKeyConflict`; `0` → `VersionConflict`; `1` o `2` → `ConcurrentConflict`.
* **Relectura antes de responder `409 /problems/concurrent-update`:** si se agotan los reintentos (o falla la versión en `TX-FINISH`), el caso de uso relee de forma consistente el estado para dar la causa real:
  * `startRide`: `IDEMPOTENCY#<key>` (→ `200` con el viaje ya iniciado), `VEHICLE#<vehicleId>#RIDE` (→ `409 /problems/vehicle-not-available`, `IN_USE`) y `USER#<userId>#RIDE` (→ `409 /problems/active-ride-exists`).
  * `finishRide`: `IDEMPOTENCY#<key>` (→ `200` con el viaje ya finalizado) y `RIDE#<rideId>` (→ `409 /problems/invalid-state-transition` si otra petición lo cerró).

**Plazos de las llamadas síncronas:** `HttpDependencyClient` aplica `3 s` por intento, incluida la lectura del cuerpo, y un **plazo total de `5 s` por dependencia** (`DEFAULT_TOTAL_DEADLINE`), reintentos y esperas incluidos. Al vencer un intento se cancela el intercambio y se cierra su conexión. Por tanto, `startRide` (`reservations` + `availability`) espera a sus dependencias `10 s` como máximo y `finishRide` (`zones`), `5 s`.

---

## 2. Vista de componentes (C4)

El siguiente diagrama de estilo C4 muestra los contenedores, componentes internos hexagonales, límites de bloque, llamadas síncronas de solo lectura y el flujo asíncrono por eventos SNS + SQS:

```mermaid
flowchart TB
    subgraph sg_clients ["Clientes y planificador (Bloque A)"]
        user_app["user-app (apps/user-app, :8096)"]
        eb["EventBridge: regla rate(1 minute)"]
        lambda_exp["Lambda: reservation-expiration"]
        dlq_exp["SQS: reservation-expiration-dlq"]
    end

    subgraph sg_res ["Microservicio reservations (Bloque A, :8093)"]
        res_api["ReservationsHttpApi (Javalin, JWT, RFC 7807)"]
        res_uc["UseCases (Create, Cancel, Expire, HandleRideEvents)"]
        res_sqs["SqsEventConsumer (consumidor idempotente)"]
        res_outbox["SnsOutboxPublisher (despacho + relé 5 s)"]
        res_db[("DynamoDB: urbanmove-reservations")]
    end

    subgraph sg_rides ["Microservicio rides (Bloque A, :8094)"]
        rides_api["RidesHttpApi (Javalin, JWT, RFC 7807)"]
        rides_uc["UseCases (StartRide, FinishRide, Queries)"]
        rides_pricing["RidePricingStrategy (BIKE / SCOOTER)"]
        rides_outbox["SnsOutboxPublisher (despacho + relé 5 s)"]
        rides_db[("DynamoDB: urbanmove-rides")]
    end

    subgraph sg_sync ["Dependencias síncronas de solo lectura (Bloque B)"]
        avail_api["availability (:8082) - GET /availability/vehicles/{vehicleId}"]
        zones_api["zones (:8083) - GET /zones/{zoneId}"]
    end

    subgraph sg_bus ["Bus de eventos (SNS + SQS con DLQ)"]
        sns["SNS: urbanmove-domain-events"]
        res_q["SQS: reservations-queue (filtro RideStarted, RideFinished)"]
        res_dlq["SQS: reservations-dlq (maxReceiveCount = 3)"]
    end

    subgraph sg_downstream ["Consumidores aguas abajo (colas SQS propias + DLQ)"]
        c_avail["availability (Bloque B)"]
        c_hist["history (Bloque C)"]
        c_tel["telemetry (Bloque B)"]
        c_notif["notifications (Bloque D)"]
        c_dlake["analytics-ingestion (Bloque C - S3 Data Lake)"]
    end

    user_app -->|"HTTPS /reservations (JWT, Idempotency-Key)"| res_api
    user_app -->|"HTTPS /rides (JWT, Idempotency-Key)"| rides_api

    eb -->|"Invocación asíncrona ScheduledEvent (cada 1 min)"| lambda_exp
    eb -.->|"Fallo de entrega del target (DeadLetterConfig)"| dlq_exp
    lambda_exp -->|"POST /reservations/expirations (JWT svc-reservation-expiration, RetryPolicy)"| res_api
    lambda_exp -.->|"Fallo de ejecución tras 2 reintentos (event_invoke_config on_failure)"| dlq_exp

    res_api --> res_uc
    res_sqs --> res_uc
    res_uc -->|"TransactWriteItems + lecturas consistentes"| res_db
    res_uc -->|"dispatch tras commit"| res_outbox
    res_outbox -->|"consulta gsi1 OUTBOX y borra"| res_db
    res_outbox -->|"VehicleReserved, ReservationCancelled, ReservationExpired"| sns

    rides_api --> rides_uc
    rides_uc --> rides_pricing
    rides_uc -->|"TransactWriteItems + lecturas consistentes"| rides_db
    rides_uc -->|"dispatch tras commit"| rides_outbox
    rides_outbox -->|"consulta gsi1 OUTBOX y borra"| rides_db
    rides_outbox -->|"RideStarted, RideFinished"| sns

    res_uc -->|"GET /availability/vehicles/{vehicleId} (timeout 3 s + reintentos)"| avail_api
    rides_uc -->|"GET /reservations/{reservationId} o /hold (timeout 3 s + reintentos)"| res_api
    rides_uc -->|"GET /availability/vehicles/{vehicleId} (timeout 3 s + reintentos)"| avail_api
    rides_uc -->|"GET /zones/{zoneId} (timeout 3 s + reintentos)"| zones_api

    sns -->|"RideStarted, RideFinished (RawMessageDelivery)"| res_q
    res_q -->|"Long polling (20 s)"| res_sqs
    res_q -.->|"Redrive tras 3 fallos"| res_dlq

    sns -->|"5 eventos (filtro eventType)"| c_avail
    sns -->|"5 eventos (proyección histórica)"| c_hist
    sns -->|"RideFinished"| c_tel
    sns -->|"VehicleReserved, ReservationCancelled, ReservationExpired, RideFinished"| c_notif
    sns -->|"Todos los eventos (sin filtro)"| c_dlake
```

---

## 3. Diagramas de secuencia

En todas las interacciones HTTP se verifica el JWT (`bearerJwt`, HS256 con `JWT_SECRET`, D1), se propaga el `X-Correlation-Id` (en cabeceras salientes, logs JSON y envelope de eventos) y las llamadas síncronas entre servicios se ejecutan con timeout de `3 s` y reintentos con espera exponencial y *jitter* solo ante fallos transitorios (`5xx`, `429`, error de red o timeout).

*(Nota de notación: en los diagramas Mermaid se omite el carácter `#` en los nombres de claves DynamoDB para evitar que el analizador léxico de Mermaid 11 los corte como comentarios; la sintaxis física exacta con `#` es la de las tablas de la sección 1.2.)*

### 3.1. Secuencia 1 · Reserva de vehículo (`POST /reservations` · `createReservation`)

Muestra la comprobación previa de idempotencia, la prevención de doble reserva (D2), la guarda contra viaje activo (`VEHICLE/<id>/RIDE`), la publicación mediante outbox (ADR-005) y todas las ramas de conflicto y degradación de dependencia.

```mermaid
sequenceDiagram
    participant APP as user-app
    participant RES as reservations (:8093)
    participant AV as availability (:8082)
    participant DDB as DynamoDB urbanmove-reservations
    participant SNS as SNS urbanmove-domain-events
    participant CONS as Consumidores (availability, history, notifications, analytics-ingestion)

    APP->>RES: POST /reservations (createReservation) {vehicleId} [JWT user, Idempotency-Key, X-Correlation-Id]
    RES->>DDB: GetItem IDEMPOTENCY/key (consistentRead)
    alt Clave ya registrada con misma operación y vehicleId
        DDB-->>RES: reservationId existente
        RES->>DDB: GetItem RESERVATION/res-0123 (consistentRead)
        DDB-->>RES: Reservation
        RES-->>APP: 200 OK (reserva existente, sin duplicar efecto ni llamar a availability)
    else Clave registrada con distinta operación o vehicleId
        DDB-->>RES: huella distinta
        RES-->>APP: 409 /problems/idempotency-key-reused
    else Clave nueva
        Note over RES,DDB: Si un hold previo del vehículo o usuario tiene expiresAt <= now, se expira en línea (expiración perezosa)
        RES->>AV: GET /availability/vehicles/{vehicleId} (getVehicleAvailability) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
        alt Vehículo no existe (404)
            AV-->>RES: 404 Not Found
            RES-->>APP: 404 /problems/not-found
        else availability no responde o 5xx tras reintentos
            AV-->>RES: timeout / 5xx
            RES-->>APP: 503 /problems/dependency-unavailable (reintentar con misma Idempotency-Key)
        else Vehículo con status != AVAILABLE
            AV-->>RES: 200 OK {status: RESERVED | IN_USE | LOW_BATTERY | WITHDRAWN | RETIRED}
            RES-->>APP: 409 /problems/vehicle-not-available (vehicleId, currentState)
        else Vehículo AVAILABLE (obtiene vehicleType y zoneId)
            AV-->>RES: 200 OK {status: AVAILABLE, vehicleType, zoneId}
            Note over RES: Calcula expiresAt = now + 15 min (Clock), guarda originCorrelationId y genera VehicleReserved
            RES->>DDB: TransactWriteItems: Put RESERVATION/res-0123 (ACTIVE, v=1), Put VEHICLE/veh-0042/HOLD (attribute_not_exists), Put USER/usr-0007/HOLD (attribute_not_exists), ConditionCheck attribute_not_exists VEHICLE/veh-0042/RIDE, Put IDEMPOTENCY/key (attribute_not_exists), Put OUTBOX/evt-1
            alt Transacción confirmada
                DDB-->>RES: OK
                RES->>SNS: Publish VehicleReserved (eventType=VehicleReserved, correlationId)
                opt Publicación SNS inmediata exitosa
                    SNS-->>RES: messageId
                    RES->>DDB: DeleteItem OUTBOX/evt-1
                end
                Note over RES,SNS: Si SNS falla, el relé cada 5 s reintenta OUTBOX/evt-1
                RES-->>APP: 201 Created (Location: /reservations/res-0123)
                SNS->>CONS: Fan-out VehicleReserved (availability: AVAILABLE -> RESERVED, history, notifications, analytics-ingestion)
            else Falla VEHICLE/veh-0042/HOLD o marcador VEHICLE/veh-0042/RIDE
                DDB-->>RES: TransactionCanceledException (candado vehículo o viaje activo)
                RES-->>APP: 409 /problems/vehicle-not-available (currentState: RESERVED o IN_USE)
            else Falla USER/usr-0007/HOLD
                DDB-->>RES: TransactionCanceledException (candado usuario)
                RES->>DDB: GetItem USER/usr-0007/HOLD (obtiene existingReservationId)
                RES-->>APP: 409 /problems/active-reservation-exists (existingReservationId)
            else Falla IDEMPOTENCY/key (petición idéntica simultánea)
                DDB-->>RES: TransactionCanceledException (idempotencia)
                RES->>DDB: GetItem IDEMPOTENCY/key + RESERVATION/res-0123
                RES-->>APP: 200 OK (misma reserva) o 409 /problems/idempotency-key-reused
            end
        end
    end
```

> **Cancelación voluntaria (`POST /reservations/{reservationId}/cancel` · `cancelReservation`):** comprueba primero `IDEMPOTENCY#<key>` (lectura consistente), luego lee `RESERVATION#<id>` (`404` si no existe, `403` si `sub != reservation.userId`). Rechaza con `400 /problems/validation` cualquier `reason` que comience por `SYSTEM_COMPENSATION:`. Si `status == ACTIVE && holdExpiresAt <= now`, la expira en línea (`ACTIVE → EXPIRED`, con borrado condicional `reservationId = :id` de ambos `HOLD`, publicando `ReservationExpired` con `originCorrelationId`) y devuelve `409 /problems/invalid-state-transition` (`currentState: EXPIRED`). Si sigue vigente, ejecuta una única `TransactWriteItems` actualizando `ACTIVE → CANCELLED` con bloqueo optimista (`version = :expected`), borrando `VEHICLE#<id>#HOLD` y `USER#<id>#HOLD` **con condición `reservationId = :id`**, guardando `IDEMPOTENCY#<key>` y `OUTBOX#ReservationCancelled`, y devuelve `200 OK` (`409 /problems/concurrent-update` si falló `version`).

---

### 3.2. Secuencia 2 · Inicio de viaje con reserva (`POST /rides` · `startRide` con `reservationId`)

Comprueba `IDEMPOTENCY` antes de cualquier llamada externa (A2), valida la reserva y la disponibilidad, persiste atómicamente en `urbanmove-rides` y convierte asíncronamente la reserva a `CONVERTED` al consumir `RideStarted` (D4), anotando además el marcador `VEHICLE/<id>/RIDE`.

```mermaid
sequenceDiagram
    participant APP as user-app
    participant RID as rides (:8094)
    participant RDDB as DynamoDB urbanmove-rides
    participant RES as reservations (:8093)
    participant AV as availability (:8082)
    participant SNS as SNS urbanmove-domain-events
    participant RQ as SQS reservations-queue
    participant RESC as reservations (SqsEventConsumer)
    participant DDBR as DynamoDB urbanmove-reservations
    participant CONS as availability / history / analytics-ingestion

    APP->>RID: POST /rides (startRide) {vehicleId, reservationId} [JWT user, Idempotency-Key, X-Correlation-Id]
    RID->>RDDB: GetItem IDEMPOTENCY/key (consistentRead)
    alt Clave ya registrada con misma operación y carga
        RDDB-->>RID: rideId existente
        RID->>RDDB: GetItem RIDE/ride-0456 (consistentRead)
        RDDB-->>RID: Ride
        RID-->>APP: 200 OK (viaje existente, sin llamar a reservations ni availability)
    else Clave registrada con distinta operación o carga
        RDDB-->>RID: huella distinta
        RID-->>APP: 409 /problems/idempotency-key-reused
    else Clave nueva
        RID->>RES: GET /reservations/{reservationId} (getReservation, consistentRead + expiración perezosa) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
        alt Reserva inexistente (404), ajena (403) o dependencia caída (503)
            RES-->>RID: 404 / 403 / timeout
            RID-->>APP: 404 / 403 / 503 (/problems/dependency-unavailable)
        else Reserva no ACTIVE (o ya EXPIRED por expiración perezosa)
            RES-->>RID: 200 OK {status: EXPIRED | CANCELLED | CONVERTED}
            RID-->>APP: 409 /problems/invalid-state-transition (currentState, action: START_RIDE)
        else reservation.vehicleId != vehicleId
            RES-->>RID: 200 OK {vehicleId distinto}
            RID-->>APP: 400 /problems/validation
        else Reserva ACTIVE vigente del usuario y vehículo
            RES-->>RID: 200 OK {status: ACTIVE, userId: sub, vehicleId}
            RID->>AV: GET /availability/vehicles/{vehicleId} (getVehicleAvailability) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
            alt Estado distinto de AVAILABLE y RESERVED (o 404 / 503)
                AV-->>RID: 200 OK {status: IN_USE | LOW_BATTERY | WITHDRAWN | RETIRED} / 404 / timeout
                RID-->>APP: 409 /problems/vehicle-not-available (o 404 / 503)
            else Estado AVAILABLE o RESERVED (absorbe retraso de VehicleReserved)
                AV-->>RID: 200 OK {status: RESERVED | AVAILABLE, vehicleType, zoneId}
                RID->>RDDB: TransactWriteItems: Put RIDE/ride-0456 (ACTIVE, v=1), Put VEHICLE/veh-0042/RIDE (attribute_not_exists), Put USER/usr-0007/RIDE (attribute_not_exists), Put IDEMPOTENCY/key (attribute_not_exists), Put OUTBOX/evt-2 (RideStarted)
                alt Conflicto de candado o idempotencia concurrente
                    RDDB-->>RID: TransactionCanceledException
                    RID-->>APP: 409 /problems/vehicle-not-available, 409 /problems/active-ride-exists, 200 OK (repetida) o 409 /problems/idempotency-key-reused
                else Transacción confirmada
                    RDDB-->>RID: OK
                    RID->>SNS: Publish RideStarted (reservationId=res-0123, correlationId)
                    opt Publicación SNS inmediata exitosa
                        SNS-->>RID: messageId
                        RID->>RDDB: DeleteItem OUTBOX/evt-2
                    end
                    RID-->>APP: 201 Created (Location: /rides/ride-0456)
                    par Fan-out a reservations (D4 + marcador viaje activo)
                        SNS->>RQ: RideStarted (RawMessageDelivery)
                        RQ->>RESC: Long polling (20 s)
                        RESC->>DDBR: TransactWriteItems: Put PROCESSED/evt-2 (attribute_not_exists), Put VEHICLE/veh-0042/RIDE (cond no existe o startedAt menor) + ConditionCheck sin RIDE_ENDED/ride-0456 (reintenta sin marcador si falla), Update RESERVATION/res-0123 (ACTIVE -> CONVERTED, convertedAt, rideId, v=expected), Delete VEHICLE/veh-0042/HOLD (cond reservationId=res-0123), Delete USER/usr-0007/HOLD (cond reservationId=res-0123)
                        DDBR-->>RESC: OK
                        RESC-->>RQ: ACK (borra mensaje)
                    and Fan-out al resto de consumidores
                        SNS->>CONS: availability (RESERVED o AVAILABLE -> IN_USE), history, analytics-ingestion
                    end
                end
            end
        end
    end
```

---

### 3.3. Secuencia 3 · Inicio de viaje sin reserva (`POST /rides` · `startRide` sin `reservationId`)

Comprueba `IDEMPOTENCY` en primer lugar (A2) y a continuación realiza la lectura consistente `GET /reservations/vehicles/{vehicleId}/hold` (`getVehicleHold`, con expiración perezosa y sin exponer datos de otros usuarios, D5).

```mermaid
sequenceDiagram
    participant APP as user-app
    participant RID as rides (:8094)
    participant RDDB as DynamoDB urbanmove-rides
    participant RES as reservations (:8093)
    participant AV as availability (:8082)
    participant SNS as SNS urbanmove-domain-events
    participant CONS as Consumidores (availability, reservations, history, analytics-ingestion)

    APP->>RID: POST /rides (startRide) {vehicleId} [sin reservationId, JWT user, Idempotency-Key, X-Correlation-Id]
    RID->>RDDB: GetItem IDEMPOTENCY/key (consistentRead)
    alt Clave ya registrada con misma operación y vehicleId
        RDDB-->>RID: rideId existente
        RID->>RDDB: GetItem RIDE/ride-0457 (consistentRead)
        RDDB-->>RID: Ride
        RID-->>APP: 200 OK (viaje existente, sin llamar a reservations ni availability)
    else Clave registrada con distinta operación o carga
        RDDB-->>RID: huella distinta
        RID-->>APP: 409 /problems/idempotency-key-reused
    else Clave nueva
        RID->>RES: GET /reservations/vehicles/{vehicleId}/hold (getVehicleHold, consistentRead + expiración perezosa) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
        alt reservations no responde tras reintentos
            RES-->>RID: timeout / 5xx
            RID-->>APP: 503 /problems/dependency-unavailable (reintentar con misma Idempotency-Key)
        else held == true y heldByRequester == false (apartado vigente por otro usuario)
            RES-->>RID: 200 OK {held: true, heldByRequester: false, reservationId: null, expiresAt}
            Note over RES: Nunca expone el reservationId ni datos del otro usuario
            RID-->>APP: 409 /problems/vehicle-not-available (vehicleId, currentState: RESERVED)
        else held == true y heldByRequester == true (reserva propia omitida en la petición)
            RES-->>RID: 200 OK {held: true, heldByRequester: true, reservationId: res-0123, expiresAt}
            Note over RID: Vincula automáticamente reservationId = res-0123
            RID->>AV: GET /availability/vehicles/{vehicleId} (getVehicleAvailability) [acepta AVAILABLE | RESERVED]
            AV-->>RID: 200 OK {status: AVAILABLE | RESERVED, vehicleType, zoneId}
            RID->>RDDB: TransactWriteItems (RIDE, VEHICLE/RIDE, USER/RIDE, IDEMPOTENCY, OUTBOX/RideStarted con reservationId=res-0123)
            RDDB-->>RID: OK
            RID->>SNS: Publish RideStarted (reservationId=res-0123)
            RID-->>APP: 201 Created (Ride con reservationId: res-0123)
            SNS->>CONS: availability (-> IN_USE), reservations (res-0123 -> CONVERTED + marcador VEHICLE/RIDE), history, analytics-ingestion
        else held == false (vehículo sin reserva vigente)
            RES-->>RID: 200 OK {held: false, heldByRequester: false, reservationId: null, expiresAt: null}
            RID->>AV: GET /availability/vehicles/{vehicleId} (getVehicleAvailability) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
            alt Vehículo no existe (404) o availability caída (503)
                AV-->>RID: 404 / timeout
                RID-->>APP: 404 /problems/not-found o 503 /problems/dependency-unavailable
            else status != AVAILABLE
                AV-->>RID: 200 OK {status: RESERVED | IN_USE | LOW_BATTERY | WITHDRAWN | RETIRED}
                RID-->>APP: 409 /problems/vehicle-not-available (vehicleId, currentState)
            else status == AVAILABLE
                AV-->>RID: 200 OK {status: AVAILABLE, vehicleType, zoneId}
                RID->>RDDB: TransactWriteItems: Put RIDE/ride-0457 (ACTIVE, reservationId=null, v=1), Put VEHICLE/veh-0018/RIDE, Put USER/usr-0007/RIDE, Put IDEMPOTENCY/key, Put OUTBOX/evt-3 (RideStarted)
                alt Conflicto de candado o idempotencia concurrente
                    RDDB-->>RID: TransactionCanceledException
                    RID-->>APP: 409 /problems/vehicle-not-available, 409 /problems/active-ride-exists, 200 OK o 409 /problems/idempotency-key-reused
                else Transacción confirmada
                    RDDB-->>RID: OK
                    RID->>SNS: Publish RideStarted (reservationId=null, correlationId)
                    opt Publicación SNS inmediata exitosa
                        SNS-->>RID: messageId
                        RID->>RDDB: DeleteItem OUTBOX/evt-3
                    end
                    RID-->>APP: 201 Created (Location: /rides/ride-0457)
                    SNS->>CONS: availability (AVAILABLE -> IN_USE), reservations (guarda marcador VEHICLE/veh-0018/RIDE + PROCESSED + ACK), history, analytics-ingestion
                end
            end
        end
    end
```

---

### 3.4. Secuencia 4 · Fin de viaje (`POST /rides/{rideId}/finish` · `finishRide`)

Valida idempotencia, pertenencia (`sub == ride.userId` para rol `user`, o rol `admin` para cierre administrativo de viajes abandonados) y la zona de destino contra `zones`; calcula duración (`Clock`) y coste preliminar (`RidePricingStrategy`, D6); libera candados y publica `RideFinished` (consumido también por `reservations` para limpiar el marcador `VEHICLE/<id>/RIDE` y registrar la lápida `RIDE_ENDED/<rideId>`).

```mermaid
sequenceDiagram
    participant APP as user-app o admin
    participant RID as rides (:8094)
    participant RDDB as DynamoDB urbanmove-rides
    participant ZON as zones (:8083)
    participant SNS as SNS urbanmove-domain-events
    participant RQ as SQS reservations-queue
    participant RESC as reservations (SqsEventConsumer)
    participant DDBR as DynamoDB urbanmove-reservations
    participant CONS as availability / telemetry / history / notifications / analytics-ingestion

    APP->>RID: POST /rides/{rideId}/finish (finishRide) {destinationZoneId, distanceKm?} [JWT user o admin, Idempotency-Key, X-Correlation-Id]
    RID->>RDDB: GetItem IDEMPOTENCY/key + GetItem RIDE/ride-0456 (consistentRead)
    alt Repetición con misma Idempotency-Key
        RDDB-->>RID: resultado previo
        RID-->>APP: 200 OK (mismo FinishedRide) o 409 /problems/idempotency-key-reused
    else Viaje inexistente (404), ajeno sin rol admin (403) o ya FINISHED (409)
        RDDB-->>RID: no encontrado / userId != sub / status == FINISHED
        RID-->>APP: 404 /problems/not-found, 403 /problems/forbidden o 409 /problems/invalid-state-transition
    else Viaje ACTIVE autorizado (dueño o admin)
        RID->>ZON: GET /zones/{destinationZoneId} (getZone) [JWT, X-Correlation-Id, timeout 3 s + reintentos]
        alt Zona desconocida (404)
            ZON-->>RID: 404 Not Found
            RID-->>APP: 400 /problems/validation (destinationZoneId inválida)
        else zones no responde tras reintentos
            ZON-->>RID: timeout / 5xx
            RID-->>APP: 503 /problems/dependency-unavailable (reintentar con misma Idempotency-Key)
        else Zona válida (200 OK)
            ZON-->>RID: 200 OK {zoneId, name, capacity, ...}
            Note over RID: durationSeconds = clock.instant() - startedAt
            Note over RID: preliminaryCost = RidePricingStrategy (BIKE 0.50+0.10/min, SCOOTER 1.00+0.17/min, ceil, HALF_UP)
            RID->>RDDB: TransactWriteItems: Update RIDE/ride-0456 (ACTIVE -> FINISHED, destinationZoneId, finishedAt, durationSeconds, distanceKm, preliminaryCost, retira gsi1, v=expected -> v+1), Delete VEHICLE/veh-0042/RIDE, Delete USER/usr-0007/RIDE, Put IDEMPOTENCY/key (attribute_not_exists), Put OUTBOX/evt-4 (RideFinished)
            alt Falla bloqueo optimista (version) o IDEMPOTENCY/key concurrente
                RDDB-->>RID: TransactionCanceledException
                RID-->>APP: 409 /problems/concurrent-update, 200 OK (misma Idempotency-Key) o 409 /problems/idempotency-key-reused
            else Transacción confirmada
                RDDB-->>RID: OK
                RID->>SNS: Publish RideFinished (preliminaryCost, durationSeconds, originZoneId, destinationZoneId, correlationId)
                opt Publicación SNS inmediata exitosa
                    SNS-->>RID: messageId
                    RID->>RDDB: DeleteItem OUTBOX/evt-4
                end
                RID-->>APP: 200 OK (FinishedRide con preliminaryCost obligatorio)
                par Fan-out a reservations (limpieza marcador viaje activo)
                    SNS->>RQ: RideFinished (RawMessageDelivery)
                    RQ->>RESC: Long polling (20 s)
                    RESC->>DDBR: TransactWriteItems: Put PROCESSED/evt-4 (attribute_not_exists), Put RIDE_ENDED/ride-0456 (TTL 7 dias), Delete VEHICLE/veh-0042/RIDE (cond no existe o rideId=ride-0456, reintenta sin Delete si es otro viaje)
                    DDBR-->>RESC: OK
                    RESC-->>RQ: ACK (borra mensaje)
                and Fan-out al resto de consumidores
                    SNS->>CONS: availability (IN_USE -> AVAILABLE o LOW_BATTERY en destinationZoneId), telemetry, history, notifications, analytics-ingestion
                end
            end
        end
    end
```

---

### 3.5. Secuencia 5 · Expiración automática (EventBridge → Lambda `reservation-expiration` → `expireReservations`)

La Lambda `reservation-expiration` no accede a DynamoDB (ADR-001, D3): dispara `POST /reservations/expirations` con el token de servicio `svc-reservation-expiration` (`roles = [admin]`, validez 15 min) y `RetryPolicy`, iterando por páginas mientras `hasMore == true`. Es `reservations` quien expira las reservas vencidas consultando `gsi1` con cota inclusiva `"<now>#~"`, borrando cada `HOLD` con condición `reservationId = :id` y publicando `ReservationExpired` con el `originCorrelationId` de cada reserva.

Ante excepciones de ejecución, es el **servicio AWS Lambda** (mediante `aws_lambda_function_event_invoke_config`, `maximum_retry_attempts = 2`) quien reintenta la invocación asíncrona y dirige el evento fallido a `reservation-expiration-dlq` vía `on_failure` (A3); el `DeadLetterConfig` del target de EventBridge cubre únicamente fallos de entrega previos a la invocación (permisos o *throttling*).

```mermaid
sequenceDiagram
    participant EB as EventBridge rate(1 minute)
    participant LAMSVC as AWS Lambda (invocación asíncrona + event_invoke_config)
    participant LAM as Handler reservation-expiration
    participant RES as reservations (:8093)
    participant DDB as DynamoDB urbanmove-reservations
    participant SNS as SNS urbanmove-domain-events
    participant DLQ as SQS reservation-expiration-dlq
    participant CONS as Consumidores (availability, history, notifications, analytics-ingestion)

    EB->>LAMSVC: Entrega asíncrona ScheduledEvent (cada 1 minuto)
    alt Fallo de entrega de EventBridge (permisos / throttling)
        EB->>DLQ: Target DeadLetterConfig envía evento no entregado
    else Entrega aceptada por AWS Lambda
        LAMSVC->>LAM: Invoca handleRequest(ScheduledEvent)
        Note over LAM: Firma JWT HS256 (sub=svc-reservation-expiration, roles=[admin], 15 min) y genera batchCorrelationId
        loop Mientras hasMore == true y quede margen de tiempo (safetyMargin)
            LAM->>RES: POST /reservations/expirations (expireReservations) {maxBatchSize: 50} [JWT admin, X-Correlation-Id, RetryPolicy 3 intentos x 3 s]
            alt Respuesta exitosa (200 OK)
                RES->>DDB: Query gsi1 (gsi1pk=ACTIVE_EXPIRATIONS, gsi1sk <= now+tilde, limit=maxBatchSize)
                DDB-->>RES: reservas ACTIVE vencidas
                loop Por cada reserva vencida del lote
                    RES->>DDB: TransactWriteItems: Update RESERVATION/res-id (ACTIVE -> EXPIRED, expiredAt, retira gsi1, cond status=ACTIVE AND version=expected), Delete VEHICLE/veh-id/HOLD (cond reservationId=res-id), Delete USER/usr-id/HOLD (cond reservationId=res-id), Put OUTBOX/evt-exp (ReservationExpired con originCorrelationId)
                    alt Transacción confirmada
                        DDB-->>RES: OK
                        RES->>SNS: Publish ReservationExpired (reservedAt, expiredAt, correlationId=originCorrelationId)
                        opt Publicación SNS inmediata exitosa
                            SNS-->>RES: messageId
                            RES->>DDB: DeleteItem OUTBOX/evt-exp
                        end
                        SNS->>CONS: Fan-out ReservationExpired (availability: RESERVED -> AVAILABLE o LOW_BATTERY, history, notifications, analytics-ingestion)
                    else Falla bloqueo optimista (cancelada, expirada en línea o convertida a la vez)
                        DDB-->>RES: TransactionCanceledException
                        Note over RES: Se omite sin error y continúa el resto del lote
                    end
                end
                RES-->>LAM: 200 OK {expiredCount, reservationIds, hasMore, processedAt}
            else Error 5xx, 429 o timeout tras agotar RetryPolicy (o 401/403)
                RES-->>LAM: 5xx / timeout / 401
                LAM-->>LAMSVC: Lanza excepción (invocación fallida)
                Note over LAMSVC,DLQ: AWS Lambda reintenta (maximum_retry_attempts = 2 en event_invoke_config)
                LAMSVC->>DLQ: Destino on_failure envía payload fallido a reservation-expiration-dlq
            end
        end
    end
```

---

### 3.6. Secuencia 6 · Compensación (5A) y bloqueo por marcador de viaje activo (5B) ante carreras residuales (D5)

Cubre **ambas direcciones** de la carrera entre `reservations` y `rides` ([ADR-007](../adr/ADR-007-reservas-sin-doble-reserva.md)):

1. **Caso 5A (reserva simultánea creada antes de que `reservations` procese `RideStarted`):** prevalece el viaje físico de B y `reservations` cancela automáticamente la reserva de A publicando `ReservationCancelled` con prefijo `SYSTEM_COMPENSATION:` y el `correlationId` del `RideStarted`. (De igual modo, si B tenía una reserva activa propia sobre otro vehículo `V1`, `reservations` también la cancela con `SYSTEM_COMPENSATION:`.)
2. **Caso 5B (reserva solicitada después de que `reservations` ya procesó `RideStarted`, mientras `availability` sigue retrasada en `AVAILABLE`):** el marcador `VEHICLE/<id>/RIDE` bloquea la transacción de `createReservation` con `409 /problems/vehicle-not-available` (`currentState: IN_USE`), evitando crear una reserva fantasma.

```mermaid
sequenceDiagram
    participant UA as Usuario A
    participant UB as Usuario B
    participant RES as reservations (:8093)
    participant RID as rides (:8094)
    participant AV as availability (:8082)
    participant SNS as SNS urbanmove-domain-events
    participant RQ as SQS reservations-queue
    participant DOWN as history / notifications / analytics-ingestion

    Note over UA,AV: Caso 5A: carrera simultánea sobre veh-0042 (inicialmente AVAILABLE y sin hold)
    UB->>RID: POST /rides (startRide) {vehicleId: veh-0042} [sin reservationId]
    RID->>RES: GET /reservations/vehicles/veh-0042/hold (getVehicleHold, consistentRead)
    RES-->>RID: 200 OK {held: false}

    par Usuario A reserva veh-0042 justo en la ventana
        UA->>RES: POST /reservations (createReservation) {vehicleId: veh-0042}
        RES->>AV: GET /availability/vehicles/veh-0042 (getVehicleAvailability)
        AV-->>RES: 200 OK {status: AVAILABLE}
        Note over RES: TransactWriteItems: RESERVATION/res-A, VEHICLE/veh-0042/HOLD, USER/usr-A/HOLD, check sin VEHICLE/veh-0042/RIDE, OUTBOX/VehicleReserved
        RES->>SNS: Publish VehicleReserved (res-A, usr-A, veh-0042)
        RES-->>UA: 201 Created (res-A)
    and Usuario B completa el inicio de viaje sobre veh-0042
        RID->>AV: GET /availability/vehicles/veh-0042 (getVehicleAvailability)
        AV-->>RID: 200 OK {status: AVAILABLE}
        Note over RID: TransactWriteItems: RIDE/ride-B, VEHICLE/veh-0042/RIDE, USER/usr-B/RIDE, OUTBOX/RideStarted
        RID->>SNS: Publish RideStarted (ride-B, usr-B, veh-0042, reservationId=null)
        RID-->>UB: 201 Created (ride-B)
    end

    Note over AV,SNS: En esta carrera con RideStarted, availability converge a IN_USE (AVAILABLE->RESERVED->IN_USE, o AVAILABLE->IN_USE y VehicleReserved tardío rechazado con WARN + ACK)
    SNS->>AV: VehicleReserved y RideStarted -> estado IN_USE

    Note over RES,RQ: Compensación automática en reservations al consumir RideStarted
    SNS->>RQ: RideStarted (ride-B, userId=usr-B, vehicleId=veh-0042, reservationId=null, correlationId=corr-B)
    RQ->>RES: SqsEventConsumer recibe RideStarted
    Note over RES: Lee VEHICLE/veh-0042/HOLD (consistentRead): encuentra res-A de usr-A != usr-B
    Note over RES: TransactWriteItems: Put PROCESSED/evt-ride, Put VEHICLE/veh-0042/RIDE (cond no existe o startedAt menor) + ConditionCheck sin RIDE_ENDED/ride-B (reintenta sin marcador si falla), Update RESERVATION/res-A (ACTIVE -> CANCELLED), Delete VEHICLE/veh-0042/HOLD (cond reservationId=res-A), Delete USER/usr-A/HOLD (cond reservationId=res-A), Put OUTBOX/ReservationCancelled (corr-B)
    RES->>SNS: Publish ReservationCancelled (res-A, usr-A, correlationId=corr-B, reason="SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-B")
    RES-->>RQ: ACK (borra mensaje)

    par Fan-out de ReservationCancelled tras la compensación
        SNS->>AV: ReservationCancelled sobre veh-0042 (ya en IN_USE)
        Note over AV: IN_USE -> releaseReservation es ilegal: log WARN, marca PROCESSED y ACK sin alterar IN_USE
    and
        SNS->>DOWN: history registra con corr-B, notifications detecta SYSTEM_COMPENSATION y avisa a Usuario A, analytics-ingestion ingesta en S3
    end

    Note over UA,AV: Caso 5B: si otro usuario intenta reservar veh-0042 mientras availability sigue retrasada en AVAILABLE
    UA->>RES: POST /reservations (createReservation) {vehicleId: veh-0042}
    RES->>AV: GET /availability/vehicles/veh-0042 (cola retrasada)
    AV-->>RES: 200 OK {status: AVAILABLE}
    Note over RES: TransactWriteItems falla ConditionCheck attribute_not_exists(VEHICLE/veh-0042/RIDE)
    RES-->>UA: 409 /problems/vehicle-not-available (vehicleId: veh-0042, currentState: IN_USE)
```

> **Límites conocidos de reordenación en `availability` (ver [ADR-007](../adr/ADR-007-reservas-sin-doble-reserva.md)):** existen dos escenarios extremos de reordenación en `availability` que hoy podrían dejar el vehículo bloqueado **indefinidamente** en `RESERVED`: (1) en una cancelación voluntaria sin viaje, si `ReservationCancelled` llega antes que `VehicleReserved`, `VehicleState.Available` rechaza `releaseReservation` y el `VehicleReserved` posterior bloquea el vehículo en `RESERVED` (no llegará ningún `ReservationExpired`, `startRide` sin reserva exige `AVAILABLE` y `RESERVED → withdrawForMaintenance` es ilegal); (2) en la compensación 5A, si `VehicleReserved` de A llegase desde la DLQ **después** de `RideFinished` de B, pasaría de `AVAILABLE` a `RESERVED` indefinidamente. Se propone al bloque B en el PR de contratos escribir una lápida `CLOSED_RES#<reservationId>` con TTL **≥ retención de `availability-dlq` (mínimo 7 días, frente a los 4 días por defecto de SQS)** al procesar `ReservationCancelled` o `ReservationExpired` —**incluso cuando la transición sea rechazada**— e ignorar con log `WARN` + ACK cualquier `VehicleReserved` tardío de esa reserva.

---

## 4. Comportamiento ante fallos y concurrencia

La tabla siguiente resume el comportamiento exacto de `reservations`, `rides` y `reservation-expiration` ante fallos de red, caídas de dependencias, entregas repetidas y carreras concurrentes:

| Escenario de fallo o carrera | Operación / componente afectado | Comportamiento del sistema | Respuesta / log y recuperación |
|---|---|---|---|
| **`availability` caído o lento** | `POST /reservations` (`createReservation`), `POST /rides` (`startRide`) | Tras comprobar `IDEMPOTENCY#` primero, el cliente HTTP ejecuta timeout de `3 s` y reintenta (máx. 3 intentos con *exponential backoff* + *jitter*, plazo total de `5 s`) solo ante errores de red, `429` o `5xx`. No se escribe nada en DynamoDB. | Devuelve `503 /problems/dependency-unavailable` con `correlationId` y log `WARN`. El cliente repite la petición de forma segura con la misma `Idempotency-Key`. |
| **`reservations` caído o lento** | `POST /rides` (`startRide` al llamar `getReservation` o `getVehicleHold`) | Tras comprobar `IDEMPOTENCY#` primero, timeout de `3 s` y hasta 3 intentos con *backoff* + *jitter* dentro de un plazo total de `5 s`. No se inicia el viaje sin comprobar el apartado o la reserva. | Devuelve `503 /problems/dependency-unavailable` con `correlationId`. Repetición segura con la misma `Idempotency-Key`. |
| **`zones` caído o lento** | `POST /rides/{rideId}/finish` (`finishRide` al llamar `getZone`) | Timeout de `3 s` y reintentos ante fallos transitorios dentro de un plazo total de `5 s`. El viaje permanece `ACTIVE` íntegro. (Si `zones` devuelve `404`, no reintenta y responde `400 /problems/validation`.) | Devuelve `503 /problems/dependency-unavailable`. El usuario (o `admin`) reintenta con la misma `Idempotency-Key` cuando `zones` se recupera. |
| **`SNS` caído o error al publicar** | Publicación desde `reservations` o `rides` tras `TransactWriteItems` | El evento ya quedó guardado en `OUTBOX#<eventId>` dentro de la misma transacción (ADR-005). `SnsOutboxPublisher` captura `SdkException` y **no falla** la respuesta HTTP (`201`/`200`). | Log `WARN` (`"Event not published yet, it will be retried"`) con `eventId` y `correlationId`. El relé periódico (`relayPending()`, cada `5 s` sobre `gsi1` `OUTBOX`) reintenta y borra el ítem al conseguir publicarlo. Cero pérdida de eventos. |
| **Evento duplicado en `reservations-queue`** | `SqsEventConsumer` de `reservations` (`RideStarted` o `RideFinished`) | Comprobación previa y escritura transaccional de `PROCESSED#<eventId>` con `attribute_not_exists(pk)` en `urbanmove-reservations`. | Log `INFO` `"Duplicate event ignored"` (con `eventId` y `correlationId`) + **ACK** en SQS. Sin efectos duplicados ni reemisión de eventos. |
| **JSON mal formado o payload inválido en `reservations-queue`** | `EventTranslator` / `SqsEventConsumer` de `reservations` | La capa anticorrupción rechaza el mensaje con log `WARN` y **no hace ACK**. Un evento válido pero no suscrito se ignora con log `INFO` + ACK. | SQS reintenta hasta `maxReceiveCount = 3` y deriva el mensaje a `reservations-dlq` para inspección y reproceso (sección 5.2). |
| **Fallo en la Lambda `reservation-expiration`** | EventBridge `rate(1 minute)` → AWS Lambda → `POST /reservations/expirations` | La Lambda aplica `RetryPolicy` (máx. 3 intentos, `3 s`, *backoff* + *jitter*) y vigila `safetyMargin`. Si agota intentos (o recibe `401`/`403`), lanza excepción. | **AWS Lambda** reintenta (`maximum_retry_attempts = 2` en `aws_lambda_function_event_invoke_config`) y envía el evento fallido a `reservation-expiration-dlq` mediante destino `on_failure` (el `DeadLetterConfig` del target de EventBridge solo cubre fallos de entrega). Al recuperarse `reservations`, el siguiente disparo de 1 minuto barre todo lo vencido sin duplicar `ReservationExpired`. |
| **Carrera 1 · N usuarios reservan el mismo vehículo a la vez** | `POST /reservations` (`createReservation`) | Candado `VEHICLE#<vehicleId>#HOLD` con `attribute_not_exists(pk)` en la única `TransactWriteItems`. | Exactamente un usuario recibe `201 Created`; los N−1 restantes reciben `409 /problems/vehicle-not-available`. |
| **Carrera 2 · Mismo usuario crea dos reservas o dos viajes simultáneos (o dos usuarios inician viaje en el mismo vehículo)** | `POST /reservations` y `POST /rides` | Candados `USER#<userId>#HOLD` (`urbanmove-reservations`), `USER#<userId>#RIDE` y `VEHICLE#<vehicleId>#RIDE` (`urbanmove-rides`) con `attribute_not_exists(pk)`. | Exactamente una petición triunfa (`201`); la concurrente recibe `409 /problems/active-reservation-exists` (`existingReservationId`), `409 /problems/active-ride-exists` (`existingRideId`) o `409 /problems/vehicle-not-available`. |
| **Carrera 3 · Cancelación vs expiración (o conversión) simultánea** | `cancelReservation`, `expireReservations` y consumidor `RideStarted` | Bloqueo optimista (`ConditionExpression`: `status = ACTIVE AND version = :expected`) en `RESERVATION#<reservationId>`, borrado condicional `reservationId = :id` de los `HOLD` y reglas componibles en `RideStarted` (ADR-007 §3). | Solo una transición se confirma. En `cancelReservation`, la perdedora devuelve `409 /problems/concurrent-update` (o `409 /problems/invalid-state-transition` si ya es `EXPIRED`/`CONVERTED`); en `expireReservations`, se omite el ítem sin error; en `RideStarted`, aunque `reservationId` ya sea `EXPIRED`/`CANCELLED` (log `WARN`), **siempre** se evalúan además `VEHICLE#<id>#HOLD` (compensando cualquier reserva de A creada tras caducar la de B), `USER#<id>#HOLD` (compensando reserva en `V1`) y el marcador `VEHICLE#<id>#RIDE` (reintentando sin marcador si `RIDE_ENDED#<rideId>` aparece en paralelo). |
| **Carrera 4 · Petición idéntica simultánea o reintento tras perder `201`** | Cualquier `POST` con `Idempotency-Key` en `reservations` y `rides` | Lectura previa consistente de `IDEMPOTENCY#<key>` (antes de llamar a dependencias) + `attribute_not_exists(pk)` en `TransactWriteItems`. | Un reintento posterior o simultáneo con la misma huella devuelve `200 OK` con el recurso ya creado incluso si la reserva ya pasó a `CONVERTED` o el vehículo a `IN_USE`. Si se reutilizó con otra operación o carga → `409 /problems/idempotency-key-reused`. |
| **Carrera 5A · Reserva (A) vs inicio de viaje sin reserva (B) simultáneos (o B con reserva activa en `V1` toma `V2`)** | `createReservation` (A) y `startRide` sin `reservationId` (B) | Compensación D5 (Secuencia 6): `reservations` consume `RideStarted` de B, detecta `VEHICLE#<id>#HOLD` de A (o `USER#<usr-B>#HOLD` en `V1`), cancela la reserva afectada, libera candados y publica `ReservationCancelled` con prefijo `SYSTEM_COMPENSATION:`. | `availability` converge a `IN_USE` (ignora `ReservationCancelled` sobre `IN_USE` con `WARN` + ACK); `history` registra con `correlationId` de B y `notifications` avisa a A. |
| **Carrera 5B · Reserva creada tras procesar `RideStarted` mientras `availability` va retrasada en `AVAILABLE` (y carrera concurrente `RideStarted` vs `RideFinished`)** | `createReservation` (A) y consumidor `RideStarted`/`RideFinished` | `RideStarted` escribe `VEHICLE#<vehicleId>#RIDE` (`attribute_not_exists(pk) OR startedAt < :startedAt`, TTL defensivo `startedAt + 24 h`, omitido si ya venció) + `ConditionCheck attribute_not_exists(RIDE_ENDED#<rideId>)`, y añade `ConditionCheck attribute_not_exists` sobre `VEHICLE#<id>#HOLD` cuando está ausente para cerrar el hueco de serialización frente a `createReservation` concurrente; `createReservation` exige `ConditionCheck attribute_not_exists(pk) OR expiresAt < :nowEpoch` sobre `VEHICLE#<id>#RIDE`; `RideFinished` incluye siempre `Delete VEHICLE#<id>#RIDE` (`attribute_not_exists(pk) OR rideId = :rideId`, reintentando sin `Delete` solo si pertenece a otro viaje) + `RIDE_ENDED#<rideId>` (TTL 7 días ≥ retención DLQ). | `createReservation` falla la condición y devuelve `409 /problems/vehicle-not-available` (`currentState: IN_USE`), sin reservas fantasma; y la serialización de `RideStarted` y `RideFinished` sobre `VEHICLE#<id>#RIDE` impide dejar marcadores huérfanos incluso con múltiples réplicas concurrentes. |
| **Carrera 6 · Barrido vence a un `RideStarted` retrasado (A2 / N4)** | `expireReservations` y `startRide` cerca del vencimiento | `expireReservations` aplica la cota exacta `holdExpiresAt <= now` (`reservations.yaml`) sin introducir ventanas muertas no contratadas. Si `startRide` valida justo antes de `holdExpiresAt` y `RideStarted` llega tras el barrido (p. ej. reinicio del consumidor), la reserva ya pasó a `EXPIRED`. | `availability` mantiene `IN_USE` (`IN_USE → releaseReservation` es ilegal: `WARN` + ACK), por lo que el viaje físico nunca se interrumpe; `RideStarted` registra auditoría `WARN` en R5 y mantiene el marcador `VEHICLE#<id>#RIDE`. |
| **Carrera 7 · `availability` responde `AVAILABLE` y el vehículo entra en `LOW_BATTERY`/`WITHDRAWN` antes de `TX-CREATE` (M6)** | `createReservation` y eventos de flota/mantenimiento en `availability` | `availability` es el dueño exclusivo del estado operativo (ADR-004) y `reservations` no replica eventos de mantenimiento (ADR-007). `TX-CREATE` puede confirmar justo antes de que `availability` rechace `VehicleReserved` sobre `LOW_BATTERY`/`WITHDRAWN` (`WARN` + ACK). | El intento posterior de `startRide` recibe `409 /problems/vehicle-not-available`; el usuario puede cancelar la reserva con `POST /reservations/{id}/cancel` para liberar `USER#<id>#HOLD` al instante (o esperar a su expiración). |
| **Evento `RideStarted` tardío o reprocesado desde DLQ tras terminar el viaje (C1)** | `SqsEventConsumer` / redrive de `reservations-dlq` | Comprueba el solape temporal frente a `RIDE_ENDED#<rideId>` (`finishedAt <= R.reservedAt`), marcadores de viajes más recientes y horizonte de 7 días antes de aplicar R2/R3a/R3b/R4. | Se registra `WARN` y se persiste `PROCESSED#<eventId>` sin convertir ni cancelar reservas creadas después del viaje. |
| **Viaje abandonado sin finalizar por el usuario** | `POST /rides/{rideId}/finish` (`finishRide`) | Además del dueño (`user`, `sub == ride.userId`), el rol `admin` está autorizado para ejecutar `finishRide` indicando la zona donde fue recuperado el vehículo. | Libera `VEHICLE#<id>#RIDE` y `USER#<id>#RIDE`, publica `RideFinished` y evita vehículos o usuarios bloqueados indefinidamente. |
| **Caída de `history`, `notifications` o `analytics` / `analytics-ingestion`** | Camino crítico: reservar, cancelar, iniciar o finalizar viaje | Desacoplamiento total vía `SNS urbanmove-domain-events` + colas SQS por consumidor (`AGENTS.md` §6.4, **degradación elegante**). | **Cero impacto** en latencia ni disponibilidad de `reservations` o `rides`. Los eventos se acumulan en las colas SQS de los consumidores caídos (o en sus DLQ) hasta que vuelvan a estar operativos. |

---

## 5. Operación, salud y reprocesamiento de DLQ

### 5.1. Comprobación de salud (`GET /health`) y observabilidad

Siguiendo el patrón de `acquisitions` e `history` (evitar reinicios en cascada en ECS si una dependencia HTTP externa se reinicia):

* **`reservations` (`:8093`):** `GET /health` comprueba `dynamodb` como dependencia **crítica** (si falla devuelve `503 DOWN` para que Docker/ECS reinicien el contenedor) y `sns`, `sqs` y `availability` como dependencias **no críticas** (se informan en `checks` pero mantienen `200 UP`). Logs JSON estructurados con `service: "reservations-service"` y `correlationId` en el MDC.
* **`rides` (`:8094`):** `GET /health` comprueba `dynamodb` como **crítica** (`503 DOWN` si falla) y `sns`, `reservations`, `availability` y `zones` como **no críticas** (informadas en `checks` sin provocar reinicios en cascada). Logs JSON estructurados con `service: "rides-service"` y `correlationId`.
* **`reservation-expiration` (Lambda):** logs en CloudWatch Logs (`/aws/lambda/reservation-expiration`), registrando `batchCorrelationId`, `expiredCount`, `hasMore` y reintentos por lote.

### 5.2. Reprocesar `reservations-dlq` (escenario de fallo 2)

`reservations-dlq` recibe los mensajes de `reservations-queue` (`RideStarted` y `RideFinished`) que fallan `3` veces consecutivas (`maxReceiveCount = 3`), por ejemplo debido a una indisponibilidad prolongada de DynamoDB, un bug corregido o un mensaje con formato inválido.

1. **Diagnosticar la causa** revisando los logs JSON de `reservations-service` por `correlationId` / `eventId` e inspeccionando los mensajes retenidos en `reservations-dlq` (sin borrarlos):

   ```bash
   # Local (LocalStack): inspeccionar mensajes en reservations-dlq
   docker compose exec localstack awslocal sqs receive-message \
     --queue-url http://localhost:4566/000000000000/reservations-dlq \
     --max-number-of-messages 5 \
     --attribute-names All
   ```

2. **Corregir la causa raíz** (restaurar servicio o tabla, o descartar mensajes sintácticamente corruptos que nunca podrán deserializarse) y verificar `GET http://localhost:8093/health` (`200 UP`).
3. **Devolver los mensajes a `reservations-queue`** mediante *redrive* (`start-message-move-task`). Gracias al consumidor idempotente (`PROCESSED#<eventId>`), a la lápida `RIDE_ENDED#<rideId>` (TTL de 7 días ≥ retención de 4 días de `reservations-dlq`), a la comprobación de solape temporal (`finishedAt <= R.reservedAt`), a las cotas `reservedAt <= startedAt + 30 s` (R3a) y `+ 5 s` (R4) y al horizonte de 7 días en `RideStarted`, reprocesar mensajes dentro de la ventana de retención de la DLQ ignora los duplicados con `INFO "Duplicate event ignored"` y los eventos obsoletos con `WARN` (si tanto `RideStarted` como `RideFinished` cayeron a la DLQ y el redrive entrega `RideStarted` primero, R3a y R4 siguen protegidos por sus cotas; solo R3b sobre una reserva ajena creada después quedaría como residuo acotado si el operador no reprocesa `RideFinished` antes):

   ```bash
   # Local (LocalStack)
   docker compose exec localstack awslocal sqs start-message-move-task \
     --source-arn arn:aws:sqs:us-east-1:000000000000:reservations-dlq \
     --destination-arn arn:aws:sqs:us-east-1:000000000000:reservations-queue

   # AWS (sustituir <cuenta>)
   aws sqs start-message-move-task \
     --source-arn arn:aws:sqs:us-east-1:<cuenta>:reservations-dlq \
     --destination-arn arn:aws:sqs:us-east-1:<cuenta>:reservations-queue
   ```

### 5.3. Reprocesar `reservation-expiration-dlq`

`reservation-expiration-dlq` recoge dos tipos de fallos diferenciados:

* **Fallos de ejecución de la Lambda** (caída de `reservations`, error `401`/`403` o agotamiento de `RetryPolicy`): los dirige el servicio AWS Lambda tras `maximum_retry_attempts = 2` mediante `aws_lambda_function_event_invoke_config` (`destination_config.on_failure`, configurado en local con `awslocal lambda put-function-event-invoke-config`).
* **Fallos de entrega de EventBridge** (permisos o *throttling* antes de invocar la función): los dirige el `DeadLetterConfig` del target de EventBridge.

Procedimiento de recuperación:

1. **Diagnosticar el fallo** comprobando la salud de `reservations` (`GET /health`) y los logs de la Lambda:

   ```bash
   # Local (LocalStack): consultar logs de la Lambda
   docker compose exec localstack awslocal logs filter-log-events \
     --log-group-name /aws/lambda/reservation-expiration
   ```

2. **Restaurar el servicio o la configuración** (`RESERVATIONS_URL`, `JWT_SECRET`, permisos) hasta que `reservations` responda `200 UP`.
3. **Ejecutar el reprocesamiento seguro:** puesto que `POST /reservations/expirations` (`expireReservations`) es naturalmente idempotente y barre **todas** las reservas `ACTIVE` con `expiresAt <= now` paginando por `hasMore`, basta con dejar correr el siguiente ciclo de `rate(1 minute)` o invocar manualmente la Lambda una vez (con `--cli-binary-format raw-in-base64-out` en AWS CLI v2):

   ```bash
   # Local (LocalStack): awslocal en LocalStack 4.14.0 usa AWS CLI v1 (payload JSON directo, sin --cli-binary-format)
   docker compose exec localstack awslocal lambda invoke \
     --function-name reservation-expiration \
     --payload '{"source":"aws.events","detail-type":"Scheduled Event","detail":{}}' \
     /tmp/expiration-response.json

   # AWS (AWS CLI v2 requiere --cli-binary-format raw-in-base64-out)
   aws lambda invoke \
     --function-name reservation-expiration \
     --cli-binary-format raw-in-base64-out \
     --payload '{"source":"aws.events","detail-type":"Scheduled Event","detail":{}}' \
     /tmp/expiration-response.json
   ```

4. **Verificar y limpiar `reservation-expiration-dlq`:** una vez confirmada la respuesta con `hasMore: false` y revisados los eventos de fallo retenidos en la DLQ, se purgan los mensajes ya atendidos para dejar la alarma de DLQ a cero:

   ```bash
   # Local (LocalStack)
   docker compose exec localstack awslocal sqs purge-queue \
     --queue-url http://localhost:4566/000000000000/reservation-expiration-dlq

   # AWS (sustituir <cuenta>)
   aws sqs purge-queue \
     --queue-url https://sqs.us-east-1.amazonaws.com/<cuenta>/reservation-expiration-dlq
   ```

*(Ver también los patrones de operación de DLQ documentados en [`history.md`](history.md) y [`maintenance-detection.md`](maintenance-detection.md).)*

### 5.4. Inspeccionar y reparar reservas en cuarentena (`gsi1pk = "BROKEN_HOLDS"`)

Cuando el barrido detecta un `BrokenHoldInvariant` (una reserva `ACTIVE` vencida cuyo `VEHICLE#<vehicleId>#HOLD` o `USER#<userId>#HOLD` apunta a otra reserva distinta), mueve el ítem a la partición `gsi1pk = "BROKEN_HOLDS"` sin modificar `status`, sin emitir eventos y sin tocar los candados `HOLD`, registrando un log `ERROR` con `reservationId`, `vehicleId` y `userId`.

Procedimiento manual de reparación:

1. **Listar los ítems en cuarentena:**
   ```bash
   aws dynamodb query \
     --table-name urbanmove-reservations \
     --index-name gsi1 \
     --key-condition-expression "gsi1pk = :p" \
     --expression-attribute-values '{":p":{"S":"BROKEN_HOLDS"}}'
   ```
2. **Inspeccionar los candados afectados** (`VEHICLE#<vehicleId>#HOLD` y `USER#<userId>#HOLD`) y la reserva a la que apuntan (`GetItem` con `--consistent-read`) para confirmar que pertenecen a una reserva legítima posterior y que la reserva en cuarentena debe cerrarse como `EXPIRED` sin tocar esos candados.
3. **Cerrar manualmente la reserva en cuarentena** retirándola de `gsi1` (sustituyendo `<resId>`, `<holdExpiresAt>` y `<version>`):
   ```bash
   aws dynamodb update-item \
     --table-name urbanmove-reservations \
     --key '{"pk":{"S":"RESERVATION#<resId>"}}' \
     --update-expression "SET #s = :expired, expiredAt = :expAt, version = :nextVer REMOVE gsi1pk, gsi1sk" \
     --condition-expression "#s = :active AND version = :ver" \
     --expression-attribute-names '{"#s":"status"}' \
     --expression-attribute-values '{
       ":expired":{"S":"EXPIRED"},
       ":expAt":{"S":"<holdExpiresAt>"},
       ":active":{"S":"ACTIVE"},
       ":ver":{"N":"<version>"},
       ":nextVer":{"N":"<version+1>"}
     }'
   ```
4. **Publicar el evento compensatorio si procede** o auditar la discrepancia en `history` y en los logs estructurados con el `originCorrelationId` de la reserva antes de dar la incidencia por cerrada.

---

## 6. Configuración de referencia

| Pieza | Variables de entorno principales |
|---|---|
| `reservations` (`:8093`) | `PORT` (`8080`, mapeado a `8093`), `AWS_REGION`, `AWS_ENDPOINT_URL`, `DYNAMODB_TABLE` (`urbanmove-reservations`), `DYNAMODB_CREATE_TABLE`, `EVENTS_TOPIC_ARN`, `EVENTS_QUEUE_URL` (`reservations-queue`), `AVAILABILITY_URL`, `RESERVATION_TTL_MINUTES` (`15`), `LIST_HISTORY_DAYS` (`90`), `JWT_SECRET` |
| `rides` (`:8094`) | `PORT` (`8080`, mapeado a `8094`), `AWS_REGION`, `AWS_ENDPOINT_URL`, `DYNAMODB_TABLE` (`urbanmove-rides`), `DYNAMODB_CREATE_TABLE`, `EVENTS_TOPIC_ARN`, `RESERVATIONS_URL`, `AVAILABILITY_URL`, `ZONES_URL`, `JWT_SECRET` |
| `reservation-expiration` (Lambda) | `RESERVATIONS_URL`, `JWT_SECRET`, `HTTP_TIMEOUT_MS` (`3000`), `MAX_ATTEMPTS` (`3`), `MAX_BATCH_SIZE` (`50`), `SAFETY_MARGIN_MS` (`15000`) |

### 6.1. Recursos Terraform requeridos para `reservations` (tarea A-17)

Cumpliendo `AGENTS.md` §8 (`data.aws_iam_role.lab_role.arn`, sin `aws_iam_role`, sin NAT Gateways y tamaño mínimo `cpu = "256"`, `memory = "512"`):

* **Tabla DynamoDB `urbanmove-reservations`:** `PAY_PER_REQUEST`, clave `pk (S)`, índices globales `gsi1` (`gsi1pk`, `gsi1sk`, `ALL`), `gsi2` (`gsi2pk`, `gsi2sk`, `ALL`) y `gsi3` (`gsi3pk`, `gsi3sk`, `ALL`), TTL activado en `expiresAt`.
* **Colas SQS y suscripción SNS:** `reservations-dlq` (retención 4 días), `reservations-queue` con `redrive_policy` (`maxReceiveCount = 3`) y `aws_sns_topic_subscription` al tópico `urbanmove-domain-events` con `raw_message_delivery = true` y `filter_policy = {"eventType": ["RideStarted", "RideFinished"]}`.
* **Servicio ECS Fargate `reservations`:** imagen en ECR (`services/reservations/Dockerfile`), `cpu = "256"`, `memory = "512"`, `assign_public_ip = true` en subredes públicas con Security Group restrictivo (permitiendo entrada al puerto `8080` solo desde el ALB / Security Group de la Lambda `reservation-expiration`), registrado con URL interna estable mediante **AWS Cloud Map** (`http://reservations.urbanmove.local:8080`) o **ALB interno**, `execution_role_arn` y `task_role_arn` = `LabRole`, `DYNAMODB_CREATE_TABLE = "false"`, `AVAILABILITY_URL`, `EVENTS_TOPIC_ARN`, `EVENTS_QUEUE_URL`, `RESERVATION_TTL_MINUTES = "15"`, `LIST_HISTORY_DAYS = "90"` y `JWT_SECRET` inyectado de forma segura.
* **Lambda `reservation-expiration` y regla EventBridge:** desplegada dentro de la VPC (`vpc_config`, **sin NAT Gateway**, comprobando previamente que `LabRole` permite gestionar ENIs) con Security Group propio que solo alcanza `reservations:8080`, `aws_cloudwatch_log_group` precreado (`depends_on`), `maximum_event_age_in_seconds` acotado y `aws_sqs_queue_policy` para `events.amazonaws.com` en `reservation-expiration-dlq`; además `reservations` restringe el token `Caller.Service` exclusivamente a `POST /reservations/expirations` (`403` en el resto de rutas); detalle completo en [`docs/architecture/reservation-expiration.md`](reservation-expiration.md#7-despliegue-en-local-y-recursos-terraform-tarea-a-17).
