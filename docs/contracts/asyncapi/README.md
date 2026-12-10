# Contratos de eventos (AsyncAPI)

Responsable: **bloque C**. Estado: **v1.0.0 — aprobado por bloque B y bloque C; pendiente de cierre por bloques A y D en sus decisiones abiertas.**

Este directorio es usado para los 14 eventos de dominio de UrbanMove (`AGENTS.md`, secciones 3.2 y 3.3). Ningún servicio ni Lambda debe publicar o consumir un evento sin que su contrato esté aquí.

## Estructura

```
asyncapi/
├── asyncapi.yaml                 # Documento AsyncAPI 3.0: canal, operaciones y mensajes
├── schemas/
│   ├── envelope.schema.json      # Envelope común obligatorio para TODOS los eventos
│   ├── common.schema.json        # Tipos compartidos: ids, vehicleType, 9 estados, money, location…
│   ├── payloads/<Evento>.payload.schema.json   # Solo el payload de cada evento
│   └── messages/<Evento>.message.schema.json   # Envelope + payload: lo que se valida de verdad
└── examples/<Evento>.json        # Un evento completo y válido de cada tipo
```

Los esquemas usan JSON Schema 2020-12 y se referencian entre sí con rutas relativas, así que el directorio funciona igual en local, en CI y dentro de una Lambda.

## Convenciones

- **Envelope** (todos los campos obligatorios, no se admiten otros):
  `eventId` (UUID v4, clave de idempotencia), `timestamp` (UTC ISO-8601, cuándo ocurrió), `source` (`urbanmove.<productor>`), `eventType`, `schemaVersion` (semver, p. ej. `"1.0.0"`), `correlationId` (UUID v4 del flujo) y `payload`.
- **`source` está fijado por evento**: un evento solo puede publicarlo su productor oficial. Por ejemplo, un `VehicleReserved` con `source: urbanmove.rides` es inválido.
- **Payloads estrictos** (`additionalProperties: false`): añadir un campo es un cambio de contrato.
- **Identificadores** con prefijo: `veh-`, `usr-`, `res-`, `ride-`, `mnt-`, `rel-`. Las zonas usan slugs (`tafira`, `mesa-y-lopez`…), cuyo catálogo es del servicio `zones` (bloque B).
- **Dinero** siempre como `{"amount": 4.88, "currency": "EUR"}`.
- **Cancelaciones por compensación (`ReservationCancelled`):** sin alterar el esquema `1.0.0`, cuando `reservations` cancela automáticamente una reserva por compensación (ADR-007, D5), rellena `payload.reason` con el prefijo estructurado `SYSTEM_COMPENSATION:` (p. ej. `SYSTEM_COMPENSATION: vehicle taken by concurrent ride ride-0458`). `reservations` rechaza ese prefijo con `400 /problems/validation` en cancelaciones de usuario (`POST /reservations/{reservationId}/cancel`), reservándolo en exclusiva al sistema. Así `dm_users`, `dm_reservations` (bloque C) y `notifications` (bloque D) distinguen con fiabilidad una compensación de una cancelación voluntaria (**aprobado por bloque C**; pendiente de confirmar con bloque D en el PR de contratos; si bloque D prefiere un campo tipado opcional `cancelledBy`, se tramitará como `schemaVersion: 1.1.0`).
- Los ejemplos de `VehicleReserved`, `RideStarted` y `RideFinished` comparten `correlationId`: es el flujo completo de una usuaria, útil para probar la trazabilidad.

## Catálogo

Todos los eventos llegan a `analytics-ingestion` (Data Lake). El resto de consumidores tiene su propia cola SQS con DLQ.

| Evento | Productor | Consumidores | Para qué |
|---|---|---|---|
| `UserRegistered` | `urbanmove.identity` | profiles, notifications, analytics-ingestion | Alta de usuario; profiles crea el perfil a partir de este evento. |
| `VehiclePurchased` | `urbanmove.acquisitions` | inventory, availability, telemetry, history, analytics-ingestion | Incorporación de un vehículo nuevo; inventory lo registra como activo. |
| `VehicleReserved` | `urbanmove.reservations` | availability, history, notifications, analytics-ingestion | Reserva creada sobre un vehículo disponible; availability lo pasa a RESERVED. |
| `ReservationCancelled` | `urbanmove.reservations` | availability, history, notifications, analytics-ingestion | Reserva cancelada por el usuario o por compensación (`reason` con prefijo `SYSTEM_COMPENSATION:`, ADR-007); el vehículo vuelve a AVAILABLE si no está en uso. |
| `ReservationExpired` | `urbanmove.reservations` | availability, history, notifications, analytics-ingestion | Reserva liberada por timeout (expiración perezosa y barrido vía `POST /reservations/expirations`; decisión abierta 1 resuelta). |
| `RideStarted` | `urbanmove.rides` | availability, reservations, history, analytics-ingestion | Inicio de uso; availability pasa el vehículo a IN_USE y reservations registra `VEHICLE#<id>#RIDE` y convierte o compensa la reserva activa (ADR-007). |
| `RideFinished` | `urbanmove.rides` | availability, reservations, telemetry, history, notifications, analytics-ingestion | Fin del viaje; availability libera el vehículo en la zona de destino y reservations borra el marcador `VEHICLE#<id>#RIDE` con lápida `RIDE_ENDED#<rideId>` (ADR-007). |
| `VehicleBatteryLow` | `urbanmove.telemetry` | maintenance-detection, availability, history, analytics-ingestion | Batería por debajo del umbral; la Lambda maintenance-detection crea la orden. |
| `VehicleWithdrawnForMaintenance` | `urbanmove.maintenance` | availability, inventory, history, notifications, analytics-ingestion | Vehículo retirado de la calle; availability lo pasa a WITHDRAWN. |
| `VehicleReturnedToService` | `urbanmove.maintenance` | availability, inventory, telemetry, history, analytics-ingestion | Vehículo listo y de vuelta en la calle; telemetry reinicia contadores de uso. |
| `DemandHotspotDetected` | `urbanmove.relocation-engine` | relocation, notifications, analytics-ingestion | La Lambda relocation-engine detecta déficit con dm_demand y propone origen y cantidad. |
| `RelocationOrderCreated` | `urbanmove.relocation` | notifications, history, analytics-ingestion | El servicio relocation crea la orden a partir del hotspot. |
| `RelocationOrderCompleted` | `urbanmove.relocation` | availability, telemetry, history, notifications, analytics-ingestion | Orden completada; availability actualiza la zona de los vehículos movidos. |
| `VehicleRetired` | `urbanmove.inventory` | availability, history, analytics-ingestion | **Evento 14, aprobado por bloques B y C; pendiente de bloques A y D** (ADR-006). Baja definitiva; availability lo pasa a RETIRED. |

## Cómo validar

```bash
cd tools
mvn -pl contract-validator test
```

Para validar el documento AsyncAPI con la herramienta oficial:

```bash
npx @asyncapi/cli validate docs/contracts/asyncapi/asyncapi.yaml
```

## Cómo cambiar un contrato

1. Abrir un PR que modifique el esquema **y** su ejemplo.
2. Subir `schemaVersion`: cambio compatible (campo opcional nuevo) → versión menor; cambio incompatible (campo obligatorio nuevo, renombrar, borrar) → versión mayor.
3. Lo aprueban el productor y todos los consumidores afectados (`AGENTS.md`, sección 9).
4. Los tests de `tools/contract-validator` deben pasar en CI.

## Decisiones abiertas (para revisar en grupo)

1. ~~**¿Quién publica `ReservationExpired`?**~~ **Resuelta en [`reservations.yaml`](../openapi/reservations.yaml) y [`docs/plan-bloque-a.md`](../../plan-bloque-a.md) (D3, pendiente de aprobación en PR de contratos):** la Lambda `reservation-expiration` (EventBridge `rate(1 minute)`) llama a `POST /reservations/expirations` con token de servicio `svc-reservation-expiration` (`roles = [admin]`), y es el servicio `reservations` (`urbanmove.reservations`) quien transiciona las reservas vencidas a `EXPIRED` y publica `ReservationExpired` por outbox, respetando ADR-001. Propuesta: la Lambda `reservation-expiration` se despierta con EventBridge, pide al servicio `reservations` que expire las reservas caducadas, y es `reservations` quien publica el evento. Así ninguna Lambda escribe en la base de datos de otro servicio (ADR-001). El `AGENTS.md` sugiere que la emite la Lambda. **Estado bloque C:** compatible con bloque C (alineado con los esquemas y `synthetic-generator`); decisión final del bloque A.
2. **Transiciones sin evento en el catálogo y evento `VehicleRetired` (ADR-006).** El enunciado solo define 13 eventos, así que no hay evento para `CHARGING`, `REPAIRING`, `READY_FOR_SERVICE`, la confirmación de una reserva ni las incidencias. Propuesta: estas transiciones se gestionan dentro de `maintenance`/`inventory` vía REST, y el tiempo fuera de servicio (MTTR) se calcula con `VehicleWithdrawnForMaintenance` → `VehicleReturnedToService`. Si hacen falta para el historial o los data marts, se amplía el catálogo con aprobación del grupo. `RETIRED` ya tiene evento propio: `VehicleRetired` (ADR-006). **Estado bloque C:** **aceptado por bloque C** — el MTTR se calcula con `VehicleReturnedToService.outOfServiceSeconds`, `dm_fleet` agrupa los estados de taller bajo `WITHDRAWN` a partir de eventos (ADR-004), y `VehicleRetired` queda aprobado en contrato (la implementación inicial del bloque C prioriza los 13 eventos base y el contrato ya soporta el evento 14).
3. **Un topic SNS o varios.** Propuesta: un único topic `urbanmove-domain-events` con filtros por `eventType` en cada suscripción SQS. Es más sencillo en Terraform. Lo decide el bloque D en el ADR-002. **En local ya funciona así** para los consumidores implementados: `infra/local/localstack/init-aws.sh` crea el tópico y una cola con DLQ por consumidor (nota: `reservations-queue` con filtro `"RideStarted RideFinished"` se añadirá a `init-aws.sh` en la tarea A-09). **Estado bloque C:** **aceptado por bloque C** (`analytics-ingestion` sin filtro para ingerir todo; `history` con filtro explícito); pendiente de formalización por bloque D en ADR-002.
4. **Datos personales en el Data Lake.** `UserRegistered` incluye email y nombre. Propuesta: la capa *trusted* los seudonimiza (hash) antes de pasar a *curated*. **Estado bloque C:** **aceptado por bloque C** — la capa *trusted* seudonimiza `email` y `fullName` con SHA-256 antes de pasar a *curated*.
5. **Suscripción de `reservations` a `RideStarted` y `RideFinished` y prefijo `SYSTEM_COMPENSATION:` (ADR-007, D4 y D5).** **Estado bloque C:** **aprobado por bloque C** — `reservations` se incorpora a `x-consumers` de `RideStarted` y `RideFinished` sin alterar esquemas ni el catálogo cerrado, y `dm_users`/`dm_reservations` distinguen las compensaciones mediante el prefijo `SYSTEM_COMPENSATION:` en `ReservationCancelled.reason`. Pendiente de confirmación por bloque D para `notifications` y alta de `reservations-queue` en `init-aws.sh` y Terraform.