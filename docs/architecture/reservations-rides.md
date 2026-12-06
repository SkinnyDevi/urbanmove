# Arquitectura de `reservations`, `rides` y `reservation-expiration`

Bloque A. Documentación arquitectónica del flujo transaccional de reservas, viajes y expiración automática de UrbanMove.

* **Contratos REST (OpenAPI 3.1):** [`reservations.yaml`](../contracts/openapi/reservations.yaml) (puerto local `:8093`), [`rides.yaml`](../contracts/openapi/rides.yaml) (puerto local `:8094`), [`availability.yaml`](../contracts/openapi/availability.yaml) (`:8082`) y [`zones.yaml`](../contracts/openapi/zones.yaml) (`:8083`).
* **Contratos de eventos (AsyncAPI 3.0):** [`asyncapi.yaml`](../contracts/asyncapi/asyncapi.yaml) y catálogo en [`docs/contracts/asyncapi/README.md`](../contracts/asyncapi/README.md).
* **Decisiones arquitectónicas relacionadas:** [ADR-001 (Base de datos por servicio)](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-004 (Propiedad del estado del vehículo)](../adr/ADR-004-propiedad-estado-vehiculo.md), [ADR-005 (DynamoDB y outbox)](../adr/ADR-005-dynamodb-y-outbox.md), [ADR-007 (Reservas sin doble reserva)](../adr/ADR-007-reservas-sin-doble-reserva.md) y [`vehicle-state-machine.md`](vehicle-state-machine.md).

---

## 1. Introducción y visión general

El ciclo transaccional de uso de un vehículo eléctrico (bicicleta o patinete) se reparte en **tres piezas independientes del Bloque A**, respetando la arquitectura hexagonal, el aislamiento de datos por servicio ([ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [`AGENTS.md`](../../AGENTS.md) §1.1.2) y el desacoplamiento por eventos sobre el bus SNS + SQS:

| Pieza | Tipo y puerto local | Responsabilidad | Base de datos exclusiva |
|---|---|---|---|
| `reservations` | Microservicio HTTP + consumidor SQS (`:8093`) | Crea, consulta, cancela y expira reservas con ventana de 15 minutos (`RESERVATION_TTL_MINUTES = 15`) y expiración perezosa; evita la doble reserva mediante candados transaccionales y marcador de viaje activo (D2); consume `RideStarted` y `RideFinished` para convertir reservas, mantener el marcador `VEHICLE#<id>#RIDE` y compensar carreras residuales (D4, D5). | `urbanmove-reservations` |
| `rides` | Microservicio HTTP (`:8094`) | Inicia y finaliza viajes (por el dueño o cierre administrativo por `admin`), garantiza un único viaje activo por usuario y por vehículo, valida la zona de destino contra `zones` y calcula duración y coste preliminar con `RidePricingStrategy` (D6). No consume eventos. | `urbanmove-rides` |
| `reservation-expiration` | Función AWS Lambda (EventBridge `rate(1 minute)`) | Dispara cada minuto `POST /reservations/expirations` (`expireReservations`) con token de servicio `svc-reservation-expiration` (rol `admin`) y `RetryPolicy` (D3). Nunca accede directamente a DynamoDB. | Ninguna |

### 1.1. Estados de los agregados (patrón State)

Ambos agregados encapsulan sus invariantes y transiciones legales con el patrón **State** (`sealed interface` con un método por acción que lanza `InvalidStateTransitionError` ante transiciones ilegales, mapeado a `409 /problems/invalid-state-transition`):

* **Agregado `Reservation` (`reservations`):** `ACTIVE → CANCELLED | EXPIRED | CONVERTED`
  * `ACTIVE`: reserva vigente con ventana de 15 minutos (`expiresAt = reservedAt + 15 min`) y **expiración perezosa**: si `expiresAt <= now`, toda lectura consistente la trata como `EXPIRED` (`getVehicleHold` devuelve `held: false`) y cualquier comando (`createReservation`, `cancelReservation`) la expira en línea publicando `ReservationExpired`. Mantiene activos los candados `VEHICLE#<vehicleId>#HOLD` y `USER#<userId>#HOLD` y guarda el `originCorrelationId` de creación. Al crearse registra `VehicleReserved`.
  * `CANCELLED`: cancelada voluntariamente por el dueño (`POST /reservations/{reservationId}/cancel`) o automáticamente por compensación (D5, `reason` con prefijo `SYSTEM_COMPENSATION:`). Libera ambos candados y registra `ReservationCancelled`.
  * `EXPIRED`: caducada por timeout cuando `expiresAt <= now` (por expiración perezosa o mediante el barrido `POST /reservations/expirations`, D3). Libera ambos candados y registra `ReservationExpired` con el `originCorrelationId` original de la reserva.
  * `CONVERTED`: convertida en viaje al consumir `RideStarted` desde `reservations-queue` cuando `reservationId` coincide con la reserva activa del mismo usuario y vehículo (D4). Anota `convertedAt` y `rideId` y libera ambos candados. No emite evento adicional.
* **Agregado `Ride` (`rides`):** `ACTIVE → FINISHED`
  * `ACTIVE` (`ActiveRide` en `rides.yaml`): viaje en curso, sin `preliminaryCost`. Mantiene activos los candados `VEHICLE#<vehicleId>#RIDE` y `USER#<userId>#RIDE`. Al crearse registra `RideStarted` (`reservationId` informado o `null` si se inició sin reserva).
  * `FINISHED` (`FinishedRide` en `rides.yaml`): viaje finalizado (`POST /rides/{rideId}/finish`, por el dueño `user` o por `admin` ante viajes abandonados) en una zona permitida (`destinationZoneId`), con `finishedAt`, `durationSeconds`, `distanceKm` (opcional) y `preliminaryCost` obligatorios. Libera ambos candados y registra `RideFinished`.

La proyección operativa del estado del vehículo (`AVAILABLE`, `RESERVED`, `IN_USE`, `LOW_BATTERY`, `WITHDRAWN`, `RETIRED`) sigue perteneciendo exclusivamente a `availability` ([ADR-004](../adr/ADR-004-propiedad-estado-vehiculo.md), [`vehicle-state-machine.md`](vehicle-state-machine.md)), que es de solo lectura por REST y aplica las transiciones al consumir los eventos publicados por `reservations` y `rides`.

### 1.2. Tablas DynamoDB propias e índices (ADR-001 y ADR-005)

Cada microservicio posee su propia tabla DynamoDB en modo bajo demanda (`PAY_PER_REQUEST`), siguiendo el patrón de tabla única con prefijos en `pk`, índice secundario disperso `gsi1` (`gsi1pk`, `gsi1sk`), índice por usuario `gsi2` (`gsi2pk`, `gsi2sk`) y escritura atómica con `TransactWriteItems` ([`docs/convenciones.md`](../convenciones.md) §8):

#### Tabla `urbanmove-reservations` (dueño exclusivo: `reservations`)

| Prefijo `pk` | Propósito | Condición / TTL | Proyección en `gsi1` (disperso) y `gsi2` (por usuario) |
|---|---|---|---|
| `RESERVATION#<reservationId>` | Agregado `Reservation` (`status`, `version`, `vehicleId`, `vehicleType`, `userId`, `zoneId`, `reservedAt`, **`holdExpiresAt`** en texto ISO-8601 `S` —serializado como `expiresAt` en JSON/eventos—, `originCorrelationId`, campos de cierre). | Lectura por id con `consistentRead(true)`. Bloqueo optimista sobre `version` y `status = ACTIVE`. **Sin atributo numérico `expiresAt` de TTL** (nunca se autoelimina). | `gsi1` (**solo mientras `status == ACTIVE`**): `gsi1pk = "ACTIVE_EXPIRATIONS"`, `gsi1sk = "<holdExpiresAt>#<reservationId>"` (al cerrar la reserva se eliminan `gsi1pk`/`gsi1sk`, evitando particiones infinitas). `gsi2` (todas las reservas): `gsi2pk = "USER#<userId>"`, `gsi2sk = "<reservedAt>#<reservationId>"`. |
| `VEHICLE#<vehicleId>#HOLD` | Candado de unicidad: a lo sumo una reserva `ACTIVE` por vehículo (D2). Guarda `reservationId`, `userId` y **`holdExpiresAt`** (texto ISO-8601 `S`, **sin atributo numérico `expiresAt` de TTL**). | `attribute_not_exists(pk)` en creación; **todo `Delete` condicionado a `reservationId = :reservationId`** (evita borrar un hold nuevo por un barrido tardío). Lectura con `consistentRead(true)` en `getVehicleHold`. | No proyectado. |
| `USER#<userId>#HOLD` | Candado de unicidad: a lo sumo una reserva `ACTIVE` por usuario. Guarda `reservationId`, `vehicleId` y **`holdExpiresAt`** (texto ISO-8601 `S`, **sin atributo numérico `expiresAt` de TTL**). | `attribute_not_exists(pk)` en creación; **todo `Delete` condicionado a `reservationId = :reservationId`**. | No proyectado. |
| `VEHICLE#<vehicleId>#RIDE` | Marcador de viaje activo escrito al consumir `RideStarted` (A1 / ADR-007). Impide crear reservas mientras `availability` va retrasada. Guarda `rideId`, `userId` y `startedAt`. | `Put` condicionado a `attribute_not_exists(pk) OR startedAt < :startedAt` (+ `ConditionCheck` sin `RIDE_ENDED#<rideId>`); `ConditionCheck attribute_not_exists(pk)` en `createReservation`; `RideFinished` incluye siempre `Delete` condicionado a `attribute_not_exists(pk) OR rideId = :rideId` (reintentando sin `Delete` solo si es de otro viaje). | No proyectado. |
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
| `listReservations` (`admin` con `status=ACTIVE` sin `userId`) / `listRides` (`maintenance`/`admin` con `status=ACTIVE` sin `userId`) | `gsi1` disperso (`ACTIVE_EXPIRATIONS` / `STATUS#ACTIVE`) | Acotado únicamente a recursos activos (cardinalidad pequeña). En `listReservations` omite ítems con `holdExpiresAt <= now`. |
| `listReservations` / `listRides` (`admin`/`maintenance` históricos globales sin `userId`) | `Scan` paginado acotado (uso administrativo; `gsi2` exige `userId`) | Para análisis histórico global o consultas por vehículo/zona a gran escala se usan `history` (`GET /history/events`, `/history/vehicles/{vehicleId}`) y `analytics` (Data Marts), no las tablas transaccionales. |

### 1.3. Cálculo de tarifa: `RidePricingStrategy` (D6)

El coste preliminar del viaje se calcula en `rides` al ejecutar `finishRide` mediante el patrón **Strategy** (`AGENTS.md` §5.4): una interfaz `RidePricingStrategy` registrada por `VehicleType`, abierta a nuevos tipos de vehículo o tarifas sin modificar el caso de uso (OCP) y exactamente alineada con `tools/synthetic-generator` (`Rules.java`) y el data mart `dm_rides`:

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
| `ReservationExpired` | `urbanmove.reservations` | `POST /reservations/expirations` (`expireReservations`) o expiración perezosa | `originCorrelationId` de la reserva original | `availability`, `history`, `notifications`, `analytics-ingestion` |
| `RideStarted` | `urbanmove.rides` | `POST /rides` (`startRide`) | De la petición `startRide` | `availability`, `reservations`, `history`, `analytics-ingestion` |
| `RideFinished` | `urbanmove.rides` | `POST /rides/{rideId}/finish` (`finishRide`) | De la petición `finishRide` | `availability`, `reservations`, `telemetry`, `history`, `notifications`, `analytics-ingestion` |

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
| **`availability` caído o lento** | `POST /reservations` (`createReservation`), `POST /rides` (`startRide`) | Tras comprobar `IDEMPOTENCY#` primero, el cliente HTTP ejecuta timeout de `3 s` y reintenta (máx. 3 intentos con *exponential backoff* + *jitter*) solo ante errores de red, `429` o `5xx`. No se escribe nada en DynamoDB. | Devuelve `503 /problems/dependency-unavailable` con `correlationId` y log `WARN`. El cliente repite la petición de forma segura con la misma `Idempotency-Key`. |
| **`reservations` caído o lento** | `POST /rides` (`startRide` al llamar `getReservation` o `getVehicleHold`) | Tras comprobar `IDEMPOTENCY#` primero, timeout de `3 s` y hasta 3 intentos con *backoff* + *jitter*. No se inicia el viaje sin comprobar el apartado o la reserva. | Devuelve `503 /problems/dependency-unavailable` con `correlationId`. Repetición segura con la misma `Idempotency-Key`. |
| **`zones` caído o lento** | `POST /rides/{rideId}/finish` (`finishRide` al llamar `getZone`) | Timeout de `3 s` y reintentos ante fallos transitorios. El viaje permanece `ACTIVE` íntegro. (Si `zones` devuelve `404`, no reintenta y responde `400 /problems/validation`.) | Devuelve `503 /problems/dependency-unavailable`. El usuario (o `admin`) reintenta con la misma `Idempotency-Key` cuando `zones` se recupera. |
| **`SNS` caído o error al publicar** | Publicación desde `reservations` o `rides` tras `TransactWriteItems` | El evento ya quedó guardado en `OUTBOX#<eventId>` dentro de la misma transacción (ADR-005). `SnsOutboxPublisher` captura `SdkException` y **no falla** la respuesta HTTP (`201`/`200`). | Log `WARN` (`"Event not published yet, it will be retried"`) con `eventId` y `correlationId`. El relé periódico (`relayPending()`, cada `5 s` sobre `gsi1` `OUTBOX`) reintenta y borra el ítem al conseguir publicarlo. Cero pérdida de eventos. |
| **Evento duplicado en `reservations-queue`** | `SqsEventConsumer` de `reservations` (`RideStarted` o `RideFinished`) | Comprobación previa y escritura transaccional de `PROCESSED#<eventId>` con `attribute_not_exists(pk)` en `urbanmove-reservations`. | Log `INFO` `"Duplicate event ignored"` (con `eventId` y `correlationId`) + **ACK** en SQS. Sin efectos duplicados ni reemisión de eventos. |
| **JSON mal formado o payload inválido en `reservations-queue`** | `EventTranslator` / `SqsEventConsumer` de `reservations` | La capa anticorrupción rechaza el mensaje con log `WARN` y **no hace ACK**. Un evento válido pero no suscrito se ignora con log `INFO` + ACK. | SQS reintenta hasta `maxReceiveCount = 3` y deriva el mensaje a `reservations-dlq` para inspección y reproceso (sección 5.2). |
| **Fallo en la Lambda `reservation-expiration`** | EventBridge `rate(1 minute)` → AWS Lambda → `POST /reservations/expirations` | La Lambda aplica `RetryPolicy` (máx. 3 intentos, `3 s`, *backoff* + *jitter*) y vigila `safetyMargin`. Si agota intentos (o recibe `401`/`403`), lanza excepción. | **AWS Lambda** reintenta (`maximum_retry_attempts = 2` en `aws_lambda_function_event_invoke_config`) y envía el evento fallido a `reservation-expiration-dlq` mediante destino `on_failure` (el `DeadLetterConfig` del target de EventBridge solo cubre fallos de entrega). Al recuperarse `reservations`, el siguiente disparo de 1 minuto barre todo lo vencido sin duplicar `ReservationExpired`. |
| **Carrera 1 · N usuarios reservan el mismo vehículo a la vez** | `POST /reservations` (`createReservation`) | Candado `VEHICLE#<vehicleId>#HOLD` con `attribute_not_exists(pk)` en la única `TransactWriteItems`. | Exactamente un usuario recibe `201 Created`; los N−1 restantes reciben `409 /problems/vehicle-not-available`. |
| **Carrera 2 · Mismo usuario crea dos reservas o dos viajes simultáneos (o dos usuarios inician viaje en el mismo vehículo)** | `POST /reservations` y `POST /rides` | Candados `USER#<userId>#HOLD` (`urbanmove-reservations`), `USER#<userId>#RIDE` y `VEHICLE#<vehicleId>#RIDE` (`urbanmove-rides`) con `attribute_not_exists(pk)`. | Exactamente una petición triunfa (`201`); la concurrente recibe `409 /problems/active-reservation-exists` (`existingReservationId`), `409 /problems/active-ride-exists` (`existingRideId`) o `409 /problems/vehicle-not-available`. |
| **Carrera 3 · Cancelación vs expiración (o conversión) simultánea** | `cancelReservation`, `expireReservations` y consumidor `RideStarted` | Bloqueo optimista (`ConditionExpression`: `status = ACTIVE AND version = :expected`) en `RESERVATION#<reservationId>`, borrado condicional `reservationId = :id` de los `HOLD` y reglas componibles en `RideStarted` (ADR-007 §3). | Solo una transición se confirma. En `cancelReservation`, la perdedora devuelve `409 /problems/concurrent-update` (o `409 /problems/invalid-state-transition` si ya es `EXPIRED`/`CONVERTED`); en `expireReservations`, se omite el ítem sin error; en `RideStarted`, aunque `reservationId` ya sea `EXPIRED`/`CANCELLED` (log `WARN`), **siempre** se evalúan además `VEHICLE#<id>#HOLD` (compensando cualquier reserva de A creada tras caducar la de B), `USER#<id>#HOLD` (compensando reserva en `V1`) y el marcador `VEHICLE#<id>#RIDE` (reintentando sin marcador si `RIDE_ENDED#<rideId>` aparece en paralelo). |
| **Carrera 4 · Petición idéntica simultánea o reintento tras perder `201`** | Cualquier `POST` con `Idempotency-Key` en `reservations` y `rides` | Lectura previa consistente de `IDEMPOTENCY#<key>` (antes de llamar a dependencias) + `attribute_not_exists(pk)` en `TransactWriteItems`. | Un reintento posterior o simultáneo con la misma huella devuelve `200 OK` con el recurso ya creado incluso si la reserva ya pasó a `CONVERTED` o el vehículo a `IN_USE`. Si se reutilizó con otra operación o carga → `409 /problems/idempotency-key-reused`. |
| **Carrera 5A · Reserva (A) vs inicio de viaje sin reserva (B) simultáneos (o B con reserva activa en `V1` toma `V2`)** | `createReservation` (A) y `startRide` sin `reservationId` (B) | Compensación D5 (Secuencia 6): `reservations` consume `RideStarted` de B, detecta `VEHICLE#<id>#HOLD` de A (o `USER#<usr-B>#HOLD` en `V1`), cancela la reserva afectada, libera candados y publica `ReservationCancelled` con prefijo `SYSTEM_COMPENSATION:`. | `availability` converge a `IN_USE` (ignora `ReservationCancelled` sobre `IN_USE` con `WARN` + ACK); `history` registra con `correlationId` de B y `notifications` avisa a A. |
| **Carrera 5B · Reserva creada tras procesar `RideStarted` mientras `availability` va retrasada en `AVAILABLE` (y carrera concurrente `RideStarted` vs `RideFinished`)** | `createReservation` (A) y consumidor `RideStarted`/`RideFinished` | `RideStarted` escribe `VEHICLE#<vehicleId>#RIDE` (`attribute_not_exists(pk) OR startedAt < :startedAt`) + `ConditionCheck attribute_not_exists(RIDE_ENDED#<rideId>)`; `createReservation` exige `ConditionCheck attribute_not_exists(VEHICLE#<id>#RIDE)`; `RideFinished` incluye siempre `Delete VEHICLE#<id>#RIDE` (`attribute_not_exists(pk) OR rideId = :rideId`, reintentando sin `Delete` solo si pertenece a otro viaje) + `RIDE_ENDED#<rideId>` (TTL 7 días ≥ retención DLQ). | `createReservation` falla la condición y devuelve `409 /problems/vehicle-not-available` (`currentState: IN_USE`), sin reservas fantasma; y la serialización de `RideStarted` y `RideFinished` sobre `VEHICLE#<id>#RIDE` impide dejar marcadores huérfanos incluso con múltiples réplicas concurrentes. |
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
3. **Devolver los mensajes a `reservations-queue`** mediante *redrive* (`start-message-move-task`). Gracias al consumidor idempotente (`PROCESSED#<eventId>` y lápida `RIDE_ENDED#<rideId>` en `urbanmove-reservations`), reprocesar cualquier evento ya aplicado se ignora con log `INFO "Duplicate event ignored"` y nunca produce conversiones ni cancelaciones duplicadas:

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
   # Local (LocalStack): invocación manual de recuperación (útil también si el scheduler de EventBridge no se dispara en local)
   docker compose exec localstack awslocal lambda invoke \
     --function-name reservation-expiration \
     --cli-binary-format raw-in-base64-out \
     --payload '{"source":"aws.events","detail-type":"Scheduled Event","detail":{}}' \
     /tmp/expiration-response.json

   # AWS: invocación manual de recuperación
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

---

## 6. Configuración de referencia

| Pieza | Variables de entorno principales |
|---|---|
| `reservations` (`:8093`) | `PORT` (`8080`, mapeado a `8093`), `AWS_REGION`, `AWS_ENDPOINT_URL`, `DYNAMODB_TABLE` (`urbanmove-reservations`), `DYNAMODB_CREATE_TABLE`, `EVENTS_TOPIC_ARN`, `EVENTS_QUEUE_URL` (`reservations-queue`), `AVAILABILITY_URL`, `RESERVATION_TTL_MINUTES` (`15`), `JWT_SECRET` |
| `rides` (`:8094`) | `PORT` (`8080`, mapeado a `8094`), `AWS_REGION`, `AWS_ENDPOINT_URL`, `DYNAMODB_TABLE` (`urbanmove-rides`), `DYNAMODB_CREATE_TABLE`, `EVENTS_TOPIC_ARN`, `RESERVATIONS_URL`, `AVAILABILITY_URL`, `ZONES_URL`, `JWT_SECRET` |
| `reservation-expiration` (Lambda) | `RESERVATIONS_URL`, `JWT_SECRET`, `HTTP_TIMEOUT_MS` (`3000`), `MAX_ATTEMPTS` (`3`), `MAX_BATCH_SIZE` (`50`), `SAFETY_MARGIN_MS` (`15000`) |
