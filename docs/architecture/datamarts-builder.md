# Construcción de los 7 Data Marts (Lambda `datamarts-builder`)

Bloque C. Código en [`lambdas/datamarts-builder/`](../../lambdas/datamarts-builder), esquemas en [`docs/datamarts/schemas/`](../datamarts/schemas) y especificación analítica en [`docs/datamarts/README.md`](../datamarts/README.md).

Consume eventos promovidos y seudonimizados de S3 (`trusted/`), los ordena de forma determinista por `(timestamp, prioridadCausal, eventId)` y materializa los **7 Data Marts oficiales** (`dm_demand`, `dm_fleet`, `dm_maintenance`, `dm_operations`, `dm_rides`, `dm_reservations`, `dm_users`) junto con el resumen consolidado (`DM_SUMMARY#`) hacia la capa `curated/` de S3 y la tabla única DynamoDB `urbanmove-analytics`. Sigue estrictamente la estructura hexagonal de referencia ([ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada por `ArchitectureBoundariesTest`.

---

## Flujo de Materialización

```mermaid
sequenceDiagram
    participant TRG as EventBridge / S3 / CLI
    participant H as DatamartsBuilderEntrypoint + Handler
    participant UC as BuildDataMartsUseCase
    participant S3T as S3TrustedEventSource (trusted/)
    participant DDB as DynamoDB urbanmove-analytics
    participant S3C as S3CuratedMartWriter (curated/)
    participant DLQ as SQS datamarts-builder-dlq

    TRG->>H: Evento (Scheduled/Rebuild o S3/SQS-S3)
    H->>H: Extraer correlationId al MDC + parseCommand
    H->>UC: execute(IncrementalFromKeys o RebuildFromPrefix)
    UC->>S3T: Leer JSONL desde trusted/
    UC->>UC: EventOrdering.sort(timestamp, priority, eventId)
    alt Modo incremental
        UC->>DDB: markIfNew(DMB_PROCESSED#eventId, TTL 30d)
        opt Evento duplicado
            UC-->>H: Log INFO "Duplicate event ignored"
        end
        UC->>DDB: Cargar estado auxiliar (VEHICLE_STATE#, RES_STATE#, REL_ORDER#, USER_ROLE#)
    end
    UC->>UC: Ejecutar los 7 agregadores + SummarySnapshotBuilder
    UC->>S3C: Escribir latest.json (+ latest_zone_hour.json) y copias fechadas
    UC->>DDB: Proyectar 7 Data Marts, DM_SUMMARY#, META#LATEST_PERIOD# y estado auxiliar
    alt Fallo no recuperable (2 reintentos)
        H-->>DLQ: OnFailure Destination -> datamarts-builder-dlq
    end
```

---

## Arquitectura Hexagonal (ADR-008)

| Capa / Paquete | Responsabilidad | Restricción |
|---|---|---|
| `architecture/model/{common,state,marts}/` | Value Objects (`ParseResult`, `ZoneRef`), máquina de 9 estados `VehicleTracker`, registros auxiliares y modelos de los 7 marts + `SummarySnapshot` | Java 21 puro (`java.*` + `architecture.*`) |
| `architecture/ports/in/build/` | Comando sellado `BuildDataMarts` (`IncrementalFromKeys` \| `RebuildFromPrefix`) y `Result` | Sin dependencias de `ports/out` |
| `architecture/ports/out/{datalake,projection}/` | Puertos `TrustedEventSource`, `CuratedMartWriter`, `AnalyticsMartStore`, `BuilderStateStore`, `ProcessedEventStore` | `Lookup<T>` sin `null` |
| `architecture/usecases/build/` | `BuildDataMartsUseCase`, `EventOrdering`, `FleetStateReplayer`, `DemandMartAggregator`, `FleetMartAggregator`, `MaintenanceMartAggregator`, `OperationsMartAggregator`, `RidesMartAggregator`, `ReservationsMartAggregator`, `UsersMartAggregator`, `SummarySnapshotBuilder` | `Objects.requireNonNull` solo en constructor DI |
| `infrastructure/{in,out,aws,config,logging}/` | `DatamartsBuilderEntrypoint` (Lazy Singleton en `Shared.INSTANCE`), `DatamartsBuilderHandler`, `S3TrustedEventSource`, `S3CuratedMartWriter`, `DynamoAnalyticsMartStore`, `DynamoBuilderStateStore`, `DynamoProcessedEventStore`, `AwsClients` (`<= 3 s`), `JsonLogEncoder` | Aislamiento entre `in/` y subpaquetes de `out/` |

---

## Decisiones Clave de Materialización

| Tema | Decisión | Referencia |
|---|---|---|
| **Orden causal determinista** | `EventOrdering` ordena los eventos por `(timestamp, priority, eventId)` (desde `UserRegistered` = 0, `VehiclePurchased` = 1 hasta `VehicleRetired` = 13) para resolver empates en el mismo segundo UTC. | [development_plan.md](../../development_plan.md) §2.2 |
| **Modos de ejecución** | `IncrementalFromKeys` deduplica por `DMB_PROCESSED#<eventId>` (TTL 30 días) y carga/persiste estado auxiliar en DynamoDB. `RebuildFromPrefix` recalcula desde `trusted/` deduplicando en el lote sin bloquear re-procesamientos completos. | `AGENTS.md` §5.5 |
| **Paridad de `dm_demand`** | Inicializa la flota con compras del día `-1` antes de la primera hora operacional, emite instantáneas horarias incluso en horas sin eventos (*quiet hours*) en ambos granos (`ZONE_HOUR_TYPE` y `ZONE_HOUR`), y aplica los umbrales `hotspotMaxAvailable = 3`, `hotspotMinSignals = 10`, `surplusMinAvailable = 6`. | [`tools/synthetic-generator/`](../../tools/synthetic-generator) |
| **Estados de taller y batería diferida** | `CHARGING`, `REPAIRING` y `READY_FOR_SERVICE` se contabilizan bajo `WITHDRAWN` (`0` desde el Data Lake, ADR-004). `VehicleBatteryLow` durante `RESERVED` o `IN_USE` marca `batteryLowPending = true` y transiciona a `LOW_BATTERY` al cancelar, expirar o finalizar viaje. | [ADR-004](../adr/ADR-004-propiedad-estado-vehiculo.md) |
| **Baja definitiva (`VehicleRetired`)** | Usa `ZoneRef.NONE` en el evento; resuelve la última `ZoneId` conocida en `VEHICLE_STATE#<vehicleId>` (o registra `ZoneRef.NONE` si es huérfano) y decrementa `withdrawnPendingCount` en `dm_maintenance` sin distorsionar `completedOrdersCount` ni `mttrSeconds`. | [ADR-006](../adr/ADR-006-evento-vehicle-retired.md) |
| **Cruce de recolocación (`dm_operations`)** | `RelocationOrderCompleted` no incluye `strategy`; el builder guarda `strategy` y `quantity` de `RelocationOrderCreated` en `REL_ORDER#<relocationOrderId>` y hace el join al completarse la orden (con fallback `THRESHOLD_RULE` si es huérfana). | [`RelocationOrderCompleted.payload.schema.json`](../contracts/asyncapi/schemas/payloads/RelocationOrderCompleted.payload.schema.json) |
| **Privacidad en `dm_users`** | Solo proyecta `userId` y `role` (nunca `emailHash` ni `fullNameHash`) y reconcilia el rol si `UserRegistered` llega después de la primera actividad. | `docs/datamarts/README.md` §5.1 |

---

## Salidas S3 Curated y Claves DynamoDB (`urbanmove-analytics`)

| Data Mart / Proyección | Rutas S3 (`s3://urbanmove-datalake/curated/...`) | Clave DynamoDB (`pk`, `sk`, `gsi1`) |
|---|---|---|
| `dm_demand` | `domain=demand/latest.json`, `latest_zone_hour.json`, `year=YYYY/month=MM/day=DD/dm_demand[_zone_hour].json` | `pk = DM_DEMAND#HOUR#<utcMillis>`, `sk = ZONE#<zoneId>#TYPE#<type>` \| `ZONE#<zoneId>#ALL`; `gsi1pk = DM_DEMAND#HOTSPOTS#<utcMillis>` (disperso) |
| `dm_fleet` | `domain=fleet/latest.json`, `year=YYYY/month=MM/day=DD/dm_fleet.json` | `pk = DM_FLEET#CURRENT`, `sk = ZONE#<zoneId\|NONE>#TYPE#<type>` |
| `dm_maintenance` | `domain=maintenance/latest.json`, `.../dm_maintenance_<periodType>_<period>.json` | `pk = DM_MAINTENANCE#<periodType>#<period>`, `sk = ZONE#<zoneId>#TYPE#<type>` |
| `dm_operations` | `domain=operations/latest.json`, `.../dm_operations_<periodType>_<period>.json` | `pk = DM_OPERATIONS#<periodType>#<period>`, `sk = ROUTE#<src>#<dst>#TYPE#<type>#<strategy>` |
| `dm_rides` | `domain=rides/latest.json`, `.../dm_rides_<periodType>_<period>.json` | `pk = DM_RIDES#<periodType>#<period>`, `sk = OD#<orig>#<dst>#SLOT#<slot>#TYPE#<type>` |
| `dm_reservations` | `domain=reservations/latest.json`, `.../dm_reservations_<periodType>_<period>.json` | `pk = DM_RESERVATIONS#<periodType>#<period>`, `sk = ZONE#<zoneId>#TYPE#<type>` |
| `dm_users` | `domain=users/latest.json`, `.../dm_users_<periodType>_<period>.json` | `pk = DM_USERS#<periodType>#<period>`, `sk = USER#<userId>` \| `SUMMARY#META`; `gsi1pk = DM_USERS#RANKING#<periodType>#<period>` |
| Resumen + punteros | *(solo DynamoDB)* | `pk = DM_SUMMARY#<periodType>#<period>`, `sk = SUMMARY#META`; `pk = META#LATEST_PERIOD#<periodType>`, `sk = LATEST` |
| Estado e idempotencia | *(solo DynamoDB)* | `VEHICLE_STATE#<id>`, `RES_STATE#<id>`, `REL_ORDER#<id>`, `USER_ROLE#<id>`, `DMB_PROCESSED#<eventId>` (TTL `expiresAt`) |

---

## Verificación frente a `synthetic-generator`

`LocalStackDatamartsIntegrationTest` ejecuta `tools/synthetic-generator` (`--seed 42 --days 7`), promueve los `12,218` eventos a formato `trusted/`, invoca `DatamartsBuilderHandler` contra LocalStack (`S3 + DynamoDB`) y verifica **paridad 100% fila a fila** (`availableAtEnd`, `demandSignals`, `hotspot`) de los `1,344` registros de `ground_truth_zone_hours.csv` y `summary.json -> hotspotCandidates` tanto en S3 (`latest_zone_hour.json`) como en DynamoDB (`DM_DEMAND#HOUR#*`).

---

## Reproceso Manual y DLQ

```bash
# Reconstrucción completa desde trusted/ en LocalStack
docker compose exec localstack awslocal lambda invoke \
  --function-name datamarts-builder \
  --payload '{"mode":"rebuild","prefix":"trusted/"}' \
  /tmp/dmb-out.json && cat /tmp/dmb-out.json

# Consultar logs estructurados JSON
docker compose exec localstack awslocal logs filter-log-events \
  --log-group-name /aws/lambda/datamarts-builder

# Inspeccionar mensajes fallidos en la DLQ
docker compose exec localstack awslocal sqs receive-message \
  --queue-url http://localhost:4566/000000000000/datamarts-builder-dlq
```

---

## Variables de Entorno y Despliegue

| Variable | Obligatoria | Defecto | Descripción |
|---|---|---|---|
| `DATALAKE_BUCKET` | Sí | — | Bucket S3 del Data Lake (`urbanmove-datalake`) |
| `ANALYTICS_TABLE` | Sí | — | Tabla DynamoDB única (`urbanmove-analytics`) |
| `AWS_REGION` | No | `us-east-1` | Región AWS |
| `AWS_ENDPOINT_URL` | No | *(vacío)* | Endpoint LocalStack (`http://localstack:4566` en local) |
| `DEDUP_TTL_DAYS` | No | `30` | Retención TTL en `DMB_PROCESSED#` |
| `ATTEMPT_TIMEOUT_MS` | No | `2000` | Timeout por intento SDK (`1..3000` ms) |
| `CALL_TIMEOUT_MS` | No | `3000` | Timeout total por llamada SDK (`1..3000` ms) |
| `SAFETY_MARGIN_MS` | No | `15000` | Margen de aviso antes del timeout de Lambda |

**AWS Academy / LocalStack:** `runtime = java21`, `memory-size = 256`, `timeout = 60`, `role = LabRole`, disparada por EventBridge (`rate(5 minutes)`) con `OnFailure` conectado a `datamarts-builder-dlq`.
