# Data Lake S3 y los 7 Data Marts (Bloque C)

Responsable: **bloque C** (`analytics-ingestion`, `datamarts-builder`, `relocation-engine`, `services/analytics`, `services/history`).

Este documento define la arquitectura analítica de UrbanMove, la estructura exacta del **Data Lake en S3 (`urbanmove-datalake`)**, las reglas de validación, deduplicación y seudonimización, el **patrón Null Object para `ZoneId` (`ZoneRef`)** y la especificación de los **7 Data Marts** (`AGENTS.md`, secciones 1.1 y 7).

---

## 1. Arquitectura analítica y separación CQRS (`AGENTS.md` 1.1 y 7)

El flujo analítico está completamente desacoplado de la ruta crítica operacional (reservas, inicio/fin de viaje y telemetría):

```mermaid
flowchart LR
    SNS["SNS urbanmove-domain-events"] -->|"Suscripción sin filtro"| SQS_AI["SQS analytics-ingestion-queue\n(+ analytics-ingestion-dlq)"]
    SQS_AI --> AI["Lambda analytics-ingestion"]
    AI -->|"1. Copia inmutable JSONL"| RAW["S3 raw/\nyear=YYYY/month=MM/day=DD/source=&lt;service&gt;/"]
    AI -->|"2. Valida AsyncAPI + dedup eventId\n+ SHA-256 PII"| TRUSTED["S3 trusted/\nevent_type=&lt;EventType&gt;/year=YYYY/month=MM/day=DD/"]
    AI -->|"3. Eventos enriquecidos JSONL"| CURATED_EVENTS["S3 curated/\ndomain=&lt;domain&gt;/events/"]
    AI -.->|"Dedup: PROCESSED#eventId"| DEDUP["DynamoDB\nurbanmove-analytics-dedup"]

    TRUSTED -->|"S3 ObjectCreated / ventana"| DMB["Lambda datamarts-builder"]
    DMB -->|"4. Agregaciones JSON (7 marts)"| CURATED["S3 curated/\ndomain=&lt;domain&gt;/"]
    DMB -->|"Proyección de lectura rápida"| DDB["DynamoDB\nurbanmove-analytics"]

    DDB --> AN["Microservicio analytics\n(GET /analytics/...)"]
    DDB -->|"dm_demand"| RE["Lambda relocation-engine"]
    RE -->|"DemandHotspotDetected"| SNS
```

### Reglas invariantes
1. **Separación Operacional vs. Analítica (`AGENTS.md` 1.1.4):** ningún microservicio operacional (`reservations`, `rides`, `availability`, `maintenance`, etc.) lee ni escribe en el Data Lake como base de datos transaccional.
2. **Degradación elegante (`AGENTS.md` 6.4):** un fallo en `analytics-ingestion`, `datamarts-builder`, `analytics` o `history` **nunca** bloquea ni impide reservar un vehículo, iniciar un viaje o finalizarlo.
3. **Independencia de `history` (`AGENTS.md` 1.1.3):** el microservicio `history` mantiene su propia proyección operacional en DynamoDB consumiendo de su cola SQS dedicada (`history-queue`), totalmente independiente del Data Lake y de los 7 Data Marts.
4. **Alcance de eventos (ADR-006):** los esquemas y reglas contemplan los 14 eventos del catálogo oficial (`docs/contracts/asyncapi/asyncapi.yaml`), incluyendo `VehicleRetired` (aprobado por bloques B y C). La implementación inicial del bloque C prioriza los 13 eventos base y deja preparado el soporte limpio para `VehicleRetired`.

---

## 2. Estructura del S3 Data Lake (`s3://urbanmove-datalake`)

- **Bucket:** `urbanmove-datalake` (en Terraform debe declararse con `force_destroy = true` para permitir `terraform destroy` limpio al cerrar cada sesión en AWS Academy, `AGENTS.md` 8.4).
- **Formato:** **JSONL** (JSON Lines, UTF-8, un objeto JSON compacto por línea) en `raw/` y `trusted/`; documentos JSON estructurados (instantáneas y particiones históricas) en `curated/`.

### 2.1. Capa Raw (`raw/`)
Almacena los eventos **inmutables** exactamente tal como llegan del bus SNS/SQS (o generados por `tools/synthetic-generator`), sin transformar el payload.

- **Ruta de partición (`AGENTS.md` 7.1):**
  ```text
  s3://urbanmove-datalake/raw/year=YYYY/month=MM/day=DD/source=<service>/<batch>.jsonl
  ```
- **Convenciones:**
  - `YYYY`, `MM`, `DD` se extraen de la fecha UTC del `timestamp` del envelope.
  - `<service>` es el valor de `source` sin el prefijo `urbanmove.` (p. ej. `source=reservations`, `source=rides`, `source=telemetry`, coincidiendo exactamente con `tools/synthetic-generator` en `OutputWriter.rawPartition`).
  - En ingesta en vivo (`analytics-ingestion`), cada lote escribe un fichero único `<yyyyMMddTHHmmssSSS>-<batchId>.jsonl` para garantizar inmutabilidad y evitar sobrescrituras concurrentes. En carga batch desde `synthetic-generator`, el fichero por partición es `events.jsonl`.

### 2.2. Capa Trusted (`trusted/`)
Contiene eventos validados, deduplicados, normalizados y libres de PII en claro.

- **Ruta de partición (`AGENTS.md` 7.1):**
  ```text
  s3://urbanmove-datalake/trusted/event_type=<EventType>/year=YYYY/month=MM/day=DD/<batch>.jsonl
  ```
- **Pipeline de promoción `raw/` → `trusted/` (`analytics-ingestion`):**
  1. **Validación contra contrato AsyncAPI:** cada mensaje se valida con `tools/contract-validator` frente a `docs/contracts/asyncapi/schemas/messages/<EventType>.message.schema.json` (incluye envelope obligatorio, `source` oficial y `additionalProperties: false`). Si falla la validación, se registra un log `ERROR` con `correlationId` y el mensaje no se confirma (ACK) para que tras `maxReceiveCount = 3` pase a `analytics-ingestion-dlq`.
  2. **Deduplicación por `eventId` (`AGENTS.md` 5.5):** antes de escribir en `trusted/`, se ejecuta una escritura condicional en la tabla DynamoDB `urbanmove-analytics-dedup`:
     - Clave: `pk = "PROCESSED#<eventId>"` con condición `attribute_not_exists(pk)` (TTL opcional para limpieza).
     - Si el `eventId` ya existe, se registra log `INFO` con `"Duplicate event ignored"` y el `correlationId`, y se confirma el mensaje SQS sin duplicar el registro en `trusted/`.
  3. **Normalización:**
     - `timestamp` y campos `date-time` en UTC ISO-8601 (`yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`).
     - Se añade `ingestedAt` (UTC ISO-8601) y `piiPseudonymized` (booleano) conforme a [`schemas/trusted-event.schema.json`](schemas/trusted-event.schema.json).
  4. **Seudonimización de PII en `UserRegistered` (Decisión abierta 4):**
     - `UserRegistered` llega a `raw/` con `payload.email` y `payload.fullName` en claro.
     - Al escribir en `trusted/`, `analytics-ingestion` normaliza `email` (`trim().toLowerCase(Locale.ROOT)`) y `fullName` (`trim()`), calcula su resumen hexadecimal en minúsculas **SHA-256** (64 caracteres hex) y sustituye ambos campos por `payload.emailHash` y `payload.fullNameHash`, eliminando `email` y `fullName` del JSON de `trusted/` y marcando `piiPseudonymized: true`.
     - `userId` (`usr-...`) y `role` (`user`, `maintenance`, `admin`) permanecen intactos para los cruces con `dm_users` sin exponer datos personales.

### 2.3. Capa Curated (`curated/`) y tabla de servicio DynamoDB
Almacena tanto los **eventos enriquecidos por dominio** ingeridos en vivo por `analytics-ingestion` como los **7 Data Marts** agregados por `datamarts-builder` (`AGENTS.md` 7.1 y 7.2).

- **Ruta de partición en S3 (`AGENTS.md` 7.1):**
  ```text
  s3://urbanmove-datalake/curated/domain=<domain>/events/year=YYYY/month=MM/day=DD/<ts>-<eventId>.jsonl
  s3://urbanmove-datalake/curated/domain=<domain>/latest.json
  s3://urbanmove-datalake/curated/domain=<domain>/year=YYYY/month=MM/day=DD/<mart>.json
  ```
  donde `<domain>` toma uno de los 7 valores: `users`, `reservations`, `rides`, `fleet`, `maintenance`, `operations`, `demand`:
  - **`events/` (`analytics-ingestion`):** registros JSONL enriquecidos con `domain`, dimensiones temporales (`eventDate`, `hourStart`, `timeSlotLabel`, `periodWeek`, `periodMonth`, `dayOfWeek`), `zoneId` (`ZoneRef`), `vehicleId`, `vehicleType`, `userId` y `demandSignal`.
  - **`latest.json` y `<mart>.json` (`datamarts-builder`):** instantáneas y cierres agregados validados contra `docs/datamarts/schemas/<mart>.schema.json`, aptos para auditoría, reprocesado y consultas SQL/Athena.
  - **DynamoDB (`urbanmove-analytics`):** tabla única en modo `PAY_PER_REQUEST` (ADR-005) donde `datamarts-builder` proyecta las vistas preagregadas para que `services/analytics` (puerto `8089`) y la Lambda `relocation-engine` respondan en milisegundos sin escanear S3 en cada petición REST.

---

## 3. Patrón Null Object para `ZoneId` (`ZoneRef`) en el Bloque C

Algunos eventos del catálogo carecen de una única zona operativa (`UserRegistered`, `VehicleRetired`) o involucran dos zonas distintas (`RideFinished` tiene `originZoneId` y `destinationZoneId`; `RelocationOrderCreated` y `RelocationOrderCompleted` tienen `sourceZoneId` y `targetZoneId`).

Para evitar deuda técnica por punteros `null` sueltos o cadenas mágicas como `"null"` o `"unknown"`, los servicios del bloque C (`history`, `analytics`) y las Lambdas (`datamarts-builder`) aplican el **patrón Null Object** mediante una jerarquía sellada en su capa `domain`:

- **Aislamiento entre servicios (`AGENTS.md` 4.1):** cada servicio define sus propios Value Objects en `domain/` sin importar código de `services/availability`.
- **Invariante de `ZoneId`:** `ZoneId` mantiene `Objects.requireNonNull(value, "zoneId")` y el patrón estricto `^[a-z0-9-]+$` (`docs/contracts/asyncapi/schemas/common.schema.json#/$defs/zoneId`).
- **Tipo sellado `ZoneRef`:**

```java
public sealed interface ZoneRef permits ZoneId, ZoneRef.None {
    ZoneRef NONE = None.INSTANCE;

    boolean isPresent();

    /** Solo para serialización en límites HTTP/JSON; nunca usar dentro de la lógica de dominio. */
    String asNullableValue();

    enum None implements ZoneRef {
        INSTANCE;

        @Override
        public boolean isPresent() {
            return false;
        }

        @Override
        public String asNullableValue() {
            return null;
        }
    }
}
```

### Reglas en cada frontera del sistema
1. **Frontera REST / OpenAPI (`history.yaml`, `analytics.yaml`):** `ZoneRef.NONE` se serializa como `null` JSON (`type: [string, 'null']` con `pattern: '^[a-z0-9-]+$'`), siguiendo la misma convención que `returnZoneId` en `maintenance.yaml` (`docs/contracts/openapi/README.md`). Nunca se expone un slug ficticio como `"none"` en la API pública.
2. **Frontera DynamoDB (GSI disperso en `history`):** cuando `zoneRef.isPresent()` es `false`, el atributo `zoneId` **no se escribe** en el item de DynamoDB, de modo que el índice secundario por zona excluye automáticamente los eventos sin zona.
3. **Frontera Data Marts (`datamarts-builder`):** en `dm_fleet`, al recibir `VehicleRetired` (que lleva `ZoneRef.NONE`), el builder consulta la última `ZoneId` conocida del vehículo en su proyección de estado (`VEHICLE_STATE#<vehicleId>`) y traslada el contador de `WITHDRAWN` a `RETIRED` dentro de esa zona (idéntico a `VehicleAvailability.retire()`). Solo si llegara un `VehicleRetired` huérfano fuera de orden sin compra previa, registra un log `WARN` y conserva `ZoneRef.NONE` (`zoneId: null` en JSON) hasta reconciliarlo.

---

## 4. Resumen de almacenamiento de los 7 Data Marts

| Data Mart | Dominio S3 Curated | Claves DynamoDB (`urbanmove-analytics`) | Esquema JSON | Actualización |
|---|---|---|---|---|
| `dm_users` | `curated/domain=users/` | `pk = DM_USERS#<periodType>#<period>`<br>`sk = USER#<userId>` | [`dm_users.schema.json`](schemas/dm_users.schema.json) | Incremental / ventana |
| `dm_reservations` | `curated/domain=reservations/` | `pk = DM_RESERVATIONS#<periodType>#<period>`<br>`sk = ZONE#<zoneId>#TYPE#<vehicleType>` | [`dm_reservations.schema.json`](schemas/dm_reservations.schema.json) | Incremental / ventana |
| `dm_rides` | `curated/domain=rides/` | `pk = DM_RIDES#<periodType>#<period>`<br>`sk = OD#<originZoneId>#<destinationZoneId>#SLOT#<slot>#TYPE#<vehicleType>` | [`dm_rides.schema.json`](schemas/dm_rides.schema.json) | Incremental / ventana |
| `dm_fleet` | `curated/domain=fleet/` | `pk = DM_FLEET#CURRENT`<br>`sk = ZONE#<zoneId>#TYPE#<vehicleType>`<br>(estado auxiliar: `pk = VEHICLE_STATE#<vehicleId>`) | [`dm_fleet.schema.json`](schemas/dm_fleet.schema.json) | Casi en tiempo real (por evento) |
| `dm_maintenance` | `curated/domain=maintenance/` | `pk = DM_MAINTENANCE#<periodType>#<period>`<br>`sk = ZONE#<zoneId>#TYPE#<vehicleType>`<br>(pendientes: `pk = MNT_PENDING#<vehicleId>`) | [`dm_maintenance.schema.json`](schemas/dm_maintenance.schema.json) | Incremental por evento |
| `dm_operations` | `curated/domain=operations/` | `pk = DM_OPERATIONS#<periodType>#<period>`<br>`sk = ROUTE#<sourceZoneId>#<targetZoneId>#TYPE#<vehicleType>#<strategy>` | [`dm_operations.schema.json`](schemas/dm_operations.schema.json) | Incremental por evento |
| `dm_demand` | `curated/domain=demand/` | `pk = DM_DEMAND#HOUR#<hourStart>`<br>`sk = ZONE#<zoneId>#TYPE#<vehicleType>` (operativo) y `ZONE#<zoneId>#ALL` (rollup) | [`dm_demand.schema.json`](schemas/dm_demand.schema.json) | Ventana horaria UTC + incremental |

> **Nota de diseño DynamoDB (ADR-005):** la tabla `urbanmove-analytics` usa clave primaria compuesta `(pk, sk)` y un índice secundario disperso `gsi1 (gsi1pk, gsi1sk)` para consultas ordenadas por ranking o déficit (p. ej. `gsi1pk = "DM_DEMAND#HOTSPOTS#<hourStart>"`, `gsi1sk = "<deficitScore>#<zoneId>"`, o `gsi1pk = "DM_USERS#RANKING#<period>"`).

#### Ítems auxiliares en `urbanmove-analytics` (proyección, resumen y estado incremental)

| Prefijo `pk` | `sk` | Propósito |
|---|---|---|
| `DM_SUMMARY#<periodType>#<period>` | `SUMMARY#META` | Resumen ejecutivo precalculado consumido por `GET /analytics/summary` |
| `DM_USERS#<periodType>#<period>` | `SUMMARY#META` | Totales agregados de `dm_users` para el periodo |
| `META#LATEST_PERIOD#<periodType>` | `LATEST` | Puntero al periodo más reciente materializado cuando se omite `period` en la API |
| `VEHICLE_STATE#<vehicleId>` | `STATE` | Estado actual (`VehicleState`), última zona conocida y `batteryLowPending` para actualizaciones incrementales |
| `RES_STATE#<reservationId>` | `STATE` | Zona, tipo e instante de `VehicleReserved` para correlacionar `RideStarted` |
| `REL_ORDER#<relocationOrderId>` | `STATE` | Estrategia y cantidad de `RelocationOrderCreated` para cruzar con `RelocationOrderCompleted` |
| `USER_ROLE#<userId>` | `STATE` | Rol oficial del usuario para reconciliar actividad fuera de orden |
| `DMB_PROCESSED#<eventId>` | `EVENT` | Registro de idempotencia del consumidor en modo incremental (con TTL en `expiresAt`) |

---

## 5. Definición detallada de los 7 Data Marts

### 5.1. `dm_users` (Usuarios)
- **Objetivo (`AGENTS.md` 7.2):** medir usuarios activos por periodo y construir el ranking de usuarios con más viajes o cancelaciones.
- **Eventos de entrada (`trusted/`):** `UserRegistered` (usa `userId` y `role`; nunca almacena `emailHash`/`fullNameHash` en el mart), `VehicleReserved`, `ReservationCancelled`, `ReservationExpired`, `RideStarted`, `RideFinished`.
- **Grano y claves:** `(periodType, period, userId)`, donde `periodType` es `DAY` (`YYYY-MM-DD`), `WEEK` (`YYYY-Www`), `MONTH` (`YYYY-MM`) o `ALL`.
- **Métricas:**
  - `registeredUsersCount` (a nivel resumen de periodo): usuarios dados de alta en el periodo.
  - `activeUsersCount` (a nivel resumen de periodo): usuarios distintos con al menos un `VehicleReserved` o `RideStarted` en el periodo.
  - Por usuario: `reservationsCount`, `cancellationsCount`, `expirationsCount`, `ridesCount`, `totalDurationSeconds`, `totalDistanceKm`, `totalSpendEur`, `lastActivityAt`, `isActive` (`reservationsCount + ridesCount > 0`).
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=users/`, DynamoDB `pk = DM_USERS#<periodType>#<period>`, esquema [`schemas/dm_users.schema.json`](schemas/dm_users.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* Top 10 usuarios con más viajes en `2026-11`: `GET /analytics/datamarts/users?periodType=MONTH&period=2026-11&sortBy=ridesCount&limit=10`.
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT userId, ridesCount, cancellationsCount, totalSpendEur
    FROM urbanmove_curated.dm_users
    WHERE periodType = 'MONTH' AND period = '2026-11'
    ORDER BY ridesCount DESC, cancellationsCount DESC
    LIMIT 10;
    ```

---

### 5.2. `dm_reservations` (Reservas)
- **Objetivo (`AGENTS.md` 7.2):** controlar la tasa de reservas expiradas y detectar las zonas donde se reservan vehículos que finalmente no se usan.
- **Eventos de entrada (`trusted/`):** `VehicleReserved`, `ReservationCancelled`, `ReservationExpired`, `RideStarted` (cuando `payload.reservationId != null`, marca la reserva como convertida a viaje).
- **Grano y claves:** `(periodType, period, zoneId, vehicleType)`.
- **Métricas:**
  - `createdCount`: total de `VehicleReserved`.
  - `convertedCount`: total de `RideStarted` con `reservationId != null` (atribuido a la zona de la reserva).
  - `cancelledCount`: total de `ReservationCancelled`.
  - `expiredCount`: total de `ReservationExpired`.
  - `unusedCount`: `cancelledCount + expiredCount`.
  - `expirationRate`: `expiredCount / createdCount` (0 si `createdCount == 0`).
  - `cancellationRate`: `cancelledCount / createdCount`.
  - `unusedRate`: `(cancelledCount + expiredCount) / createdCount`.
  - `conversionRate`: `convertedCount / createdCount`.
  - `avgReservationLeadSeconds`: media de `(RideStarted.startedAt - VehicleReserved.timestamp)` para reservas convertidas.
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=reservations/`, DynamoDB `pk = DM_RESERVATIONS#<periodType>#<period>`, esquema [`schemas/dm_reservations.schema.json`](schemas/dm_reservations.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* Zonas con mayor tasa de reservas no utilizadas: `GET /analytics/datamarts/reservations?periodType=DAY&period=2026-11-09`.
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT zoneId,
           SUM(createdCount) AS created,
           SUM(expiredCount) AS expired,
           ROUND(CAST(SUM(expiredCount) AS DOUBLE) / NULLIF(SUM(createdCount), 0), 4) AS expirationRate,
           ROUND(CAST(SUM(unusedCount) AS DOUBLE) / NULLIF(SUM(createdCount), 0), 4) AS unusedRate
    FROM urbanmove_curated.dm_reservations
    WHERE periodType = 'WEEK' AND period = '2026-W46'
    GROUP BY zoneId
    ORDER BY unusedRate DESC;
    ```

---

### 5.3. `dm_rides` (Viajes)
- **Objetivo (`AGENTS.md` 7.2):** obtener la matriz origen-destino más frecuente, la duración media y el coste medio de los viajes por franja horaria.
- **Eventos de entrada (`trusted/`):** `RideFinished` (contiene `originZoneId`, `destinationZoneId`, `vehicleType`, `startedAt`, `finishedAt`, `durationSeconds`, `distanceKm`, `preliminaryCost.amount`).
- **Grano y claves:** `(periodType, period, timeSlotLabel, originZoneId, destinationZoneId, vehicleType)`, donde `timeSlotLabel` agrupa la hora UTC de inicio (`startedAt`) en franjas horarias (`00-06`, `06-10`, `10-14`, `14-18`, `18-22`, `22-24` o `HH:00-HH+1:00` en grano horario).
- **Métricas:**
  - `ridesCount`: número de viajes completados.
  - `totalDurationSeconds`, `avgDurationSeconds`, `avgDurationMinutes`.
  - `totalDistanceKm`, `avgDistanceKm` (si `distanceKm` está presente; en los contratos actuales es opcional).
  - `totalRevenueEur`, `avgCostEur` (media de `preliminaryCost.amount` en EUR).
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=rides/`, DynamoDB `pk = DM_RIDES#<periodType>#<period>`, esquema [`schemas/dm_rides.schema.json`](schemas/dm_rides.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* Pares origen-destino más frecuentes: `GET /analytics/datamarts/rides?periodType=WEEK&period=2026-W46&timeSlot=06-10`.
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT originZoneId, destinationZoneId, timeSlotLabel,
           SUM(ridesCount) AS totalRides,
           ROUND(SUM(totalDurationSeconds) / 60.0 / NULLIF(SUM(ridesCount), 0), 2) AS avgDurationMinutes,
           ROUND(SUM(totalRevenueEur) / NULLIF(SUM(ridesCount), 0), 2) AS avgCostEur
    FROM urbanmove_curated.dm_rides
    WHERE periodType = 'DAY' AND period = '2026-11-09'
    GROUP BY originZoneId, destinationZoneId, timeSlotLabel
    ORDER BY totalRides DESC
    LIMIT 10;
    ```

---

### 5.4. `dm_fleet` (Flota)
- **Objetivo (`AGENTS.md` 7.2):** ofrecer la distribución casi en tiempo real de vehículos en los 9 estados oficiales por zona y tipo de vehículo.
- **Eventos de entrada (`trusted/`):** `VehiclePurchased`, `VehicleReserved`, `ReservationCancelled`, `ReservationExpired`, `RideStarted`, `RideFinished`, `VehicleBatteryLow`, `VehicleWithdrawnForMaintenance`, `VehicleReturnedToService`, `RelocationOrderCompleted`, y `VehicleRetired` (ADR-006).
- **Grano y claves:** `(zoneId, vehicleType)` en instantánea actual (`snapshotAt`) y cierres diarios (`YYYY-MM-DD`).
- **Métricas (contadores por los 9 estados oficiales de `AGENTS.md` 3.4):**
  - `availableCount` (`AVAILABLE`)
  - `reservedCount` (`RESERVED`)
  - `inUseCount` (`IN_USE`)
  - `lowBatteryCount` (`LOW_BATTERY`)
  - `withdrawnCount` (`WITHDRAWN`)
  - `chargingCount` (`CHARGING`) — *ver nota ADR-004*
  - `repairingCount` (`REPAIRING`) — *ver nota ADR-004*
  - `readyForServiceCount` (`READY_FOR_SERVICE`) — *ver nota ADR-004*
  - `retiredCount` (`RETIRED`) — *actualizado cuando llegue `VehicleRetired` (ADR-006)*
  - `totalCount` (suma de los 9 estados), `activeFleetCount` (`totalCount - retiredCount`).
- **Reglas de consistencia con la máquina de estados (`docs/architecture/vehicle-state-machine.md`):**
  - **Estados de taller (ADR-004):** `CHARGING`, `REPAIRING` y `READY_FOR_SERVICE` no emiten eventos por el bus; desde el Data Lake se reportan como `0` y esos vehículos quedan contabilizados dentro de `WITHDRAWN`. Si el `operational-dashboard` necesita el desglose interno del taller, lo consulta directamente a `maintenance`.
  - **Batería baja diferida:** si `VehicleBatteryLow` llega mientras el vehículo está en `RESERVED` o `IN_USE`, se marca `batteryLowPending = true` en `VEHICLE_STATE#<vehicleId>` y pasa a `LOW_BATTERY` al liberarse la reserva o terminar el viaje (idéntico a `VehicleAvailability`).
  - **Baja definitiva (`VehicleRetired`, ADR-006):** al recibir `VehicleRetired` (que usa `ZoneRef.NONE`), se transiciona `WITHDRAWN → RETIRED` conservando el último `zoneId` conocido en `VEHICLE_STATE#<vehicleId>`.
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=fleet/`, DynamoDB `pk = DM_FLEET#CURRENT`, esquema [`schemas/dm_fleet.schema.json`](schemas/dm_fleet.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* `GET /analytics/datamarts/fleet?zoneId=tafira`
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT zoneId, vehicleType, availableCount, reservedCount, inUseCount,
           lowBatteryCount, withdrawnCount, retiredCount
    FROM urbanmove_curated.dm_fleet_latest
    ORDER BY zoneId, vehicleType;
    ```

---

### 5.5. `dm_maintenance` (Mantenimiento)
- **Objetivo (`AGENTS.md` 7.2):** contabilizar los vehículos pendientes de recarga/reparación y calcular el tiempo medio fuera de servicio (**MTTR**).
- **Eventos de entrada (`trusted/`):** `VehicleBatteryLow`, `VehicleWithdrawnForMaintenance`, `VehicleReturnedToService`, y `VehicleRetired` (ADR-006).
- **Grano y claves:** `(periodType, period, zoneId, vehicleType)`.
- **Métricas:**
  - `lowBatteryAlertsCount`: eventos `VehicleBatteryLow` recibidos en el periodo.
  - `lowBatteryPendingCount` (instantánea actual): vehículos en `LOW_BATTERY` aún no retirados a taller.
  - `withdrawnPendingCount` (instantánea actual): vehículos actualmente en taller (`WITHDRAWN`) esperando vuelta al servicio.
  - `withdrawalsByReason`: desglose de retiradas (`LOW_BATTERY`, `BREAKDOWN`, `EXCESS_USAGE`, `INSPECTION`, `VANDALISM`).
  - `completedOrdersCount`: total de `VehicleReturnedToService`.
  - `completedByWork`: desglose por `workPerformed` (`RECHARGE`, `REPAIR`, `INSPECTION`).
  - `totalOutOfServiceSeconds`: suma de `VehicleReturnedToService.outOfServiceSeconds`.
  - `mttrSeconds`: `totalOutOfServiceSeconds / completedOrdersCount` (0 si `completedOrdersCount == 0`).
  - `mttrHours`: `mttrSeconds / 3600.0`.
- **Regla con `VehicleRetired`:** si un vehículo retirado en taller recibe `VehicleRetired`, sale de `withdrawnPendingCount` sin sumar a `completedOrdersCount` ni distorsionar el MTTR.
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=maintenance/`, DynamoDB `pk = DM_MAINTENANCE#<periodType>#<period>`, esquema [`schemas/dm_maintenance.schema.json`](schemas/dm_maintenance.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* `GET /analytics/datamarts/maintenance?periodType=WEEK&period=2026-W46`
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT zoneId, vehicleType,
           SUM(withdrawnPendingCount) AS currentlyInWorkshop,
           ROUND(SUM(totalOutOfServiceSeconds) / 3600.0 / NULLIF(SUM(completedOrdersCount), 0), 2) AS mttrHours
    FROM urbanmove_curated.dm_maintenance
    WHERE periodType = 'WEEK' AND period = '2026-W46'
    GROUP BY zoneId, vehicleType;
    ```

---

### 5.6. `dm_operations` (Operaciones de recolocación)
- **Objetivo (`AGENTS.md` 7.2):** medir las órdenes de recolocación creadas frente a completadas y su demora media de ejecución.
- **Eventos de entrada (`trusted/`):** `RelocationOrderCreated`, `RelocationOrderCompleted`.
- **Grano y claves:** `(periodType, period, sourceZoneId, targetZoneId, vehicleType, strategy)`.
- **Métricas:**
  - `ordersCreatedCount`: total de `RelocationOrderCreated`.
  - `ordersCompletedCount`: total de `RelocationOrderCompleted`.
  - `ordersPendingCount`: órdenes creadas sin `RelocationOrderCompleted` asociado en el estado actual.
  - `completionRate`: `ordersCompletedCount / ordersCreatedCount`.
  - `plannedVehiclesCount`: suma de `RelocationOrderCreated.quantity`.
  - `movedVehiclesCount`: suma de `len(RelocationOrderCompleted.vehicleIds)`.
  - `totalExecutionSeconds`: suma de `(completedAt - createdAt)` en segundos.
  - `avgExecutionSeconds`: `totalExecutionSeconds / ordersCompletedCount`.
  - `totalDelaySeconds`: suma de `RelocationOrderCompleted.delaySeconds` (retraso respecto al `dueAt` objetivo).
  - `avgDelaySeconds`: `totalDelaySeconds / ordersCompletedCount`.
  - `onTimeOrdersCount`: órdenes completadas con `delaySeconds == 0`.
  - `onTimeRate`: `onTimeOrdersCount / ordersCompletedCount`.
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=operations/`, DynamoDB `pk = DM_OPERATIONS#<periodType>#<period>`, esquema [`schemas/dm_operations.schema.json`](schemas/dm_operations.schema.json).
- **Ejemplos de consulta:**
  - *API / DynamoDB:* `GET /analytics/datamarts/operations?periodType=DAY&period=2026-11-16`
  - *SQL / Athena sobre S3 curated:*
    ```sql
    SELECT strategy,
           SUM(ordersCreatedCount) AS created,
           SUM(ordersCompletedCount) AS completed,
           ROUND(CAST(SUM(totalDelaySeconds) AS DOUBLE) / NULLIF(SUM(ordersCompletedCount), 0), 1) AS avgDelaySeconds
    FROM urbanmove_curated.dm_operations
    WHERE periodType = 'MONTH' AND period = '2026-11'
    GROUP BY strategy;
    ```

---

### 5.7. `dm_demand` (Demanda y alimentación de `relocation-engine`)
- **Objetivo (`AGENTS.md` 7.2 y 5.4):** detectar déficit o superávit de recursos por zona, franja horaria y tipo de vehículo, alimentando directamente a la Lambda `relocation-engine` para emitir `DemandHotspotDetected`.
- **Eventos de entrada (`trusted/`):**
  - **Señales de demanda:** `VehicleReserved`, `RideStarted` (solo cuando `payload.reservationId == null`).
  - **Disponibilidad al cierre de la hora:** todos los eventos que alteran disponibilidad y zona (`VehiclePurchased`, `VehicleReserved`, `ReservationCancelled`, `ReservationExpired`, `RideStarted`, `RideFinished`, `VehicleBatteryLow`, `VehicleWithdrawnForMaintenance`, `VehicleReturnedToService`, `RelocationOrderCompleted`, `VehicleRetired`).
- **Ventana temporal:** ventanas horarias UTC exactas de 1 hora: `[hourStart, hourEnd)` donde `hourStart = YYYY-MM-DDTHH:00:00.000Z` y `hourEnd = hourStart + 1h` (mismo formato que `timeSlot` en `DemandHotspotDetected.payload.schema.json`).
- **Fórmula exacta de señales de demanda (alineada con `synthetic-generator`):**
  ```text
  demandSignals = count(VehicleReserved) + count(RideStarted WHERE payload.reservationId IS NULL)
  ```
  > Un viaje precedido de reserva ya generó su señal en `VehicleReserved`, por lo que `RideStarted` con `reservationId != null` **no** vuelve a sumarse. Esto coincide exactamente con `Simulator.onRequest` y `SummaryBuilder` en `tools/synthetic-generator`.
- **Dos granos complementarios en `dm_demand`:**
  1. **Grano operativo (`grain = "ZONE_HOUR_TYPE"`):** `(hourStart, zoneId, vehicleType)` — alimenta directamente a `relocation-engine` (`DemandHotspotDetected` exige `vehicleType`) y a los filtros de `analytics`.
  2. **Rollup por zona y hora (`grain = "ZONE_HOUR"`):** `(hourStart, zoneId)` — agrega todos los tipos (`BIKE + SCOOTER`) de esa zona y hora para contrastar automáticamente contra `ground_truth_zone_hours.csv` del generador sintético.
- **Regla de déficit y superávit (`AGENTS.md` 5.4 y `Rules.java`):**
  - `availableAtEnd`: número de vehículos en estado `AVAILABLE` en la zona al instante `hourEnd`.
  - **Déficit (`hotspot`):**
    ```text
    hotspot = (availableAtEnd < 3) AND (demandSignals > 10)
    ```
    (`hotspotMaxAvailable = 3`, `hotspotMinSignals = 10` en `Rules.java`).
  - **Superávit (para seleccionar `suggestedSourceZoneId` en `relocation-engine`):**
    - Zonas distintas de la zona en déficit (`candidateZoneId != zoneId`) con `availableAtEnd >= surplusThreshold` (por defecto `6` vehículos disponibles de ese tipo o en la zona), priorizando la de mayor excedente neto (`availableAtEnd - demandSignals`).
    - `suggestedQuantity = max(1, min(targetDeficit, availableAtEnd - surplusReserve))`, garantizando siempre `suggestedSourceZoneId != zoneId` y `suggestedQuantity >= 1` exigidos por `services/relocation` (`Route`).
- **Almacenamiento y esquema:** `s3://urbanmove-datalake/curated/domain=demand/`, DynamoDB `pk = DM_DEMAND#HOUR#<hourStart>`, esquema [`schemas/dm_demand.schema.json`](schemas/dm_demand.schema.json).

---

## 6. Verificación automática de `dm_demand` contra `synthetic-generator`

El módulo [`tools/synthetic-generator`](../../tools/synthetic-generator/README.md) genera con semilla fija (`--seed 42 --days 7`) el fichero `ground_truth_zone_hours.csv` con las columnas exactas:

```csv
hourStart,zoneId,availableAtEnd,demandSignals,unmetRequests,hotspot
2026-11-09T07:00:00.000Z,las-canteras,12,8,0,false
```

> Nota: `unmetRequests` solo existe en la salida del simulador como referencia porque no existe ningún evento de "petición fallida" en el catálogo oficial de AsyncAPI (`SummaryBuilder.java`).

### Procedimiento de verificación automatizada
1. Generar el dataset de referencia:
   ```bash
   java -jar tools/synthetic-generator/target/synthetic-generator.jar --seed 42 --days 7
   ```
2. Ejecutar `analytics-ingestion` y `datamarts-builder` (en local o test de integración) sobre los eventos `raw/` generados.
3. Consultar el rollup `ZONE_HOUR` de `dm_demand` (desde `curated/domain=demand/` o `GET /analytics/datamarts/demand?grain=ZONE_HOUR`).
4. Comprobar fila a fila por `(hourStart, zoneId)`:
   - `dm_demand.availableAtEnd == csv.availableAtEnd`
   - `dm_demand.demandSignals == csv.demandSignals`
   - `dm_demand.hotspot == csv.hotspot`
   - Las horas marcadas con `hotspot == true` coinciden 100 % con `summary.json -> hotspotCandidates`.
