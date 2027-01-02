# Microservicios Java de UrbanMove

Todos los servicios Java son módulos de este proyecto Maven (`services/pom.xml`), que fija las versiones en un solo sitio.

**Pila:** Java 25 · **Javalin 7** (HTTP) · AWS SDK v2 (DynamoDB, SNS, SQS) · Jackson · Nimbus JOSE (JWT) · Logback.
Sin framework de inyección: cada servicio conecta sus piezas a mano en su clase `*Application` (inyección por constructor, `AGENTS.md` 4.2). Así se ve todo el grafo de objetos en un solo método y el arranque tarda menos de un segundo.

```bash
cd services
mvn test                 # todos los tests de todos los servicios (necesita Docker para los de integración)
mvn -pl zones test       # solo un servicio
```

## La plantilla: `zones`

`zones` es el servicio más sencillo y sirve de **modelo para todos los demás**. Cumple lo que exige el `AGENTS.md`:

| Requisito | Dónde está |
|---|---|
| Arquitectura hexagonal (4) | Paquetes `domain`, `application`, `infrastructure`, `interfaces` |
| Inyección por constructor, dominio sin dependencias técnicas (4.2) | `ZonesApplication.start`: único sitio donde se crean y conectan las piezas |
| `GET /health` (6.3) | `interfaces/http/HealthCheckHandler.java` + `infrastructure/health/` |
| Logs JSON con `correlationId` (6.1, 6.2) | `interfaces/http/ZonesHttpApi.java` (lo pone en el MDC) + `infrastructure/logging/JsonLogEncoder.java` + `logback.xml` |
| Errores RFC 7807 con `correlationId` (3.1) | `interfaces/http/ZonesHttpApi.java` (manejadores de excepciones) + `ApiProblem.java` |
| JWT con roles (3.1) | `interfaces/http/JwtVerifier.java` + `Role.java`; cada ruta declara sus roles al registrarse |
| Base de datos propia (ADR-001, ADR-005) | `infrastructure/dynamo/ZonesTable.java` (diseño y creación de la tabla) + `DynamoZoneRepository.java` |
| Timeouts en llamadas de red (6.4) | `infrastructure/aws/AwsClients.java`: 2 s por intento y 3 s por llamada |
| Sin secretos en el repo (8.5) | `infrastructure/ServiceConfig.java`: `JWT_SECRET` solo por variable de entorno, y nunca se imprimen |
| Tests unitarios, de contrato y de integración (9.4) | `src/test/java/.../unit`, `contract`, `integration` |

Los tres tipos de test:

- **unit**: dominio y casos de uso con un repositorio falso en memoria. Sin red ni Docker; tardan milisegundos.
- **integration**: arrancan el servicio completo contra DynamoDB en LocalStack 4.14.0 (Testcontainers) y le hacen peticiones HTTP: seguridad, errores, correlationId, semilla.
- **contract**: comprueban que las respuestas reales cumplen el `.yaml` de `docs/contracts/openapi/`. Si el código y el contrato dejan de coincidir, fallan.

## Crear un servicio nuevo a partir de la plantilla

1. **Contrato primero.** El `.yaml` del servicio tiene que existir en `docs/contracts/openapi/` (y los eventos en `asyncapi/`).
2. Copia `services/zones/` a `services/<servicio>/` y cambia `artifactId`, `finalName`, `mainClass`, el paquete `com.urbanmove.zones`, el nombre en `ServiceConfig` y `<service>` en `logback.xml`.
3. Añade `<module><servicio></module>` en `services/pom.xml`.
4. Sustituye el dominio, los casos de uso, el repositorio y los manejadores HTTP, y conéctalos en `*Application.start`. Lo transversal (`ZonesHttpApi` salvo las rutas, `ApiProblem`, `JwtVerifier`, `Role`, `HealthCheckHandler`, `JsonLogEncoder`, `AwsClients`) se copia tal cual: es infraestructura técnica, sin lógica de negocio (`AGENTS.md` 4.1).
5. Cambia `ZonesTable` por el diseño de la tabla del servicio (claves e índices).
6. En `docker-compose.yml`: añade el servicio con su `DYNAMODB_TABLE` y `DYNAMODB_CREATE_TABLE: "true"`.
7. Adapta el test de contrato al `.yaml` del servicio.

## maintenance: DynamoDB y eventos

`maintenance` sigue la misma plantilla, pero **publicando eventos** en SNS ([ADR-005](../docs/adr/ADR-005-dynamodb-y-outbox.md)). Es el modelo para los servicios que publican eventos:

| Pieza | Dónde está |
|---|---|
| Puertos de la aplicación (lectura, escritura, idempotencia, publicación) | `application/port/` |
| Casos de uso: abrir orden y acciones del técnico, con `Idempotency-Key` | `application/OpenMaintenanceOrderUseCase.java`, `PerformOrderActionUseCase.java` |
| Tabla única y su diseño (`pk`, índice `gsi1`, TTL) | `infrastructure/dynamo/MaintenanceTable.java` |
| Transacciones con condiciones (una orden activa por vehículo, versión, idempotencia) | `infrastructure/dynamo/DynamoMaintenanceRepository.java` |
| Envelope de los eventos (`AGENTS.md` 3.2) | `infrastructure/events/EventEnvelopes.java` |
| Publicación en SNS y reintento de los pendientes (outbox) | `infrastructure/events/SnsOutboxPublisher.java` |
| Timeouts y reintentos de los clientes de AWS | `infrastructure/aws/AwsClients.java` |

Los tests de integración arrancan **LocalStack 4.14.0** (DynamoDB, SNS y SQS) con Testcontainers, suscriben una cola al tópico y comprueban los eventos que llegan. Los de contrato validan las respuestas contra `maintenance.yaml` y los eventos contra `docs/contracts/asyncapi`.

## availability: consumidor de eventos

`availability` es el primer servicio que **consume** eventos: lee su cola SQS (`availability-queue`) y mantiene en DynamoDB el estado operativo de cada vehículo. Su API REST es de solo lectura.

| Pieza | Dónde está |
|---|---|
| Traducción del JSON del bus a los hechos que le importan (capa anticorrupción) | `infrastructure/events/EventTranslator.java` |
| Bucle de lectura de la cola con long polling, ACK y reintentos | `infrastructure/events/SqsEventConsumer.java` |
| Consumidor idempotente: marca `PROCESSED#eventId` en la misma transacción que el cambio | `application/ApplyVehicleEventUseCase.java` + `infrastructure/dynamo/DynamoVehicleRepository.java` |
| Índice para "vehículos AVAILABLE en esta zona y de este tipo" | `infrastructure/dynamo/AvailabilityTable.java` |
| Flota inicial (los 100 vehículos del generador) | `infrastructure/seed/JsonFleetSeedSource.java` + `resources/seed/vehicles.json` |

Qué hace con cada mensaje:

| Caso | Resultado | ¿Se borra de la cola? |
|---|---|---|
| Evento aplicado | El vehículo cambia de estado o de zona | Sí |
| Mismo `eventId` otra vez | "Duplicate event ignored" | Sí |
| Transición ilegal (p. ej. fuera de orden) | Se registra como `REJECTED` | Sí |
| Evento que availability no consume | Se ignora | Sí |
| Vehículo desconocido, JSON roto, DynamoDB caído | Error en el log | **No**: SQS lo reintenta y, tras 3 intentos, va a la DLQ |

## history: proyección histórica independiente (bloque C)

`history` (puerto `8088`, contrato `docs/contracts/openapi/history.yaml`) es un servicio independiente (`AGENTS.md` 1.1.3) que construye una proyección histórica de solo lectura consumiendo los 12 eventos suscritos en `history-queue` (+ `history-dlq`). No publica eventos.

| Pieza | Dónde está |
|---|---|
| Diseño de tabla única `(pk, sk)` e índices dispersos (`gsi_zone`, `gsi_correlation`, `gsi_event_type`) | `infrastructure/dynamo/HistoryTable.java` |
| Proyección transaccional atómica (`PROCESSED#eventId` permanente sin TTL, `EVENTS`, `VEHICLE#`, `USER#`) y paginación inversa | `infrastructure/dynamo/DynamoHistoryRepository.java` |
| Traducción de los 12 eventos suscritos (incluyendo múltiples `vehicleIds` en `RelocationOrderCompleted`) y descarte limpio de los no suscritos | `infrastructure/events/EventTranslator.java` |
| Bucle de lectura de `history-queue` con long polling, propagación de `correlationId` y reintentos a DLQ | `infrastructure/events/SqsEventConsumer.java` |
| Registro idempotente y consultas (`404` solo si la entidad no tiene historial) | `application/RecordHistoryEventUseCase.java`, `application/*History*UseCase.java` |
| Patrón Null Object para eventos sin zona única (`VehicleRetired` → `zoneId: null` en JSON y omitido de `gsi_zone`) | `domain/ZoneRef.java` |

## analytics: API analítica sobre los 7 Data Marts (bloque C)

`analytics` (puerto local `8089`, contrato [`docs/contracts/openapi/analytics.yaml`](../docs/contracts/openapi/analytics.yaml), arquitectura [`docs/architecture/analytics.md`](../docs/architecture/analytics.md)) expone en solo lectura el resumen consolidado (`GET /analytics/summary`) y los 7 Data Marts (`dm_users`, `dm_reservations`, `dm_rides`, `dm_fleet`, `dm_maintenance`, `dm_operations`, `dm_demand`) leyendo la tabla DynamoDB `urbanmove-analytics` materializada por `lambdas/datamarts-builder`. No publica ni consume eventos. Sigue la estructura hexagonal de referencia ([ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada por `ArchitectureBoundariesTest`.

| Pieza | Dónde está |
|---|---|
| Modelos inmutables con `ParseResult` y `ZoneRef.NONE` | `architecture/model/{access,common,summary,demand,fleet,maintenance,operations,rides,reservations,users}/` |
| Puertos `Get*` y lectores de persistencia (`SummaryReader`, `*MartReader`, `Lookup<T>`) | `architecture/ports/{in,out/persistence}/` |
| Casos de uso de consulta y autorización por rol (`admin` para `/users`; `maintenance`/`admin` para el resto) | `architecture/usecases/*/` |
| Tabla única `urbanmove-analytics`, cursor opaco `UserCursor` y lectura por `pk`/`sk`/`gsi1` | `infrastructure/out/persistence/` (`AnalyticsTable`, `AnalyticsItems`, `Dynamo*Reader`) |
| API HTTP Javalin 7, validación acumulada RFC 7807, `TokenVerifier`, `HealthCheckHandler` (`<= 2 s`) y `AnalyticsApplication` | `infrastructure/{in/http,health,config}/` |

## identity: cuentas de acceso, autenticación y roles (bloque A)

`identity` (puerto local `8091`, contrato [`docs/contracts/openapi/identity.yaml`](../docs/contracts/openapi/identity.yaml), arquitectura [`docs/architecture/identity.md`](../docs/architecture/identity.md)) gestiona el registro, inicio de sesión, baja lógica y administración de roles (`user`, `maintenance`, `admin`). Es el servicio de referencia de la estructura hexagonal definida en [ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md) (`architecture/{model, ports, usecases}` + `infrastructure/{in, out, health, config}`, verificada automáticamente por `ArchitectureBoundariesTest`; los límites de tamaño y forma, por `StyleRulesTest`). No almacena datos de perfil (propiedad de `profiles`) y publica `UserRegistered` en SNS mediante outbox transaccional.

| Pieza | Dónde está |
|---|---|
| Agregado sellado `UserAccount` (`ActiveAccount` \| `DeletedAccount`) y `Caller` (`Human` \| `Service`) | `architecture/model/account/lifecycle/`, `architecture/model/access/` |
| Puertos de entrada/salida y casos de uso (registro idempotente, login anti-enumeración, baja lógica, roles, siembra) | `architecture/ports/{in,out}/`, `architecture/usecases/` |
| Tabla única `urbanmove-identity` (`USER#`, `EMAIL#`, `META#ACTIVE_ADMINS`, `IDEMPOTENCY#` con TTL 24 h, `OUTBOX#`, `gsi1`) | `infrastructure/out/persistence/` |
| PBKDF2-HMAC-SHA512 ($\ge 210\,000$ iteraciones, OWASP, `verifyDummy`) y emisión JWT HS256 (8 h) | `infrastructure/out/security/` |
| Envelope `UserRegistered` y relé de outbox a SNS cada 5 s | `infrastructure/out/events/` |
| Adaptador HTTP Javalin 7, validación acumulada y `TokenVerifier` (`svc-*` rechazado en `/users*`) | `infrastructure/in/http/` |
| Health check operativo en paralelo ($\le 2\text{ s}$; `dynamodb` crítico, `sns` no crítico) y composición manual | `infrastructure/health/`, `infrastructure/config/IdentityApplication.java` |
| Semilla demo sin contraseñas (`SEED_USERS_PASSWORD` opcional en entorno) | `infrastructure/out/seeding/`, `resources/seed/users.json` |

## profiles: perfiles, preferencias y baja lógica (bloque A)

`profiles` (puerto local `8092`, contrato [`docs/contracts/openapi/profiles.yaml`](../docs/contracts/openapi/profiles.yaml), arquitectura [`docs/architecture/profiles.md`](../docs/architecture/profiles.md)) sigue la misma estructura hexagonal de referencia ([ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada por `ArchitectureBoundariesTest`. No valida credenciales ni emite JWT.

| Pieza | Dónde está |
|---|---|
| Agregado sellado `Profile` (`Active` \| `Deleted` sin PII) y `ProfilePatch` con `PatchField.NonNull` | `architecture/model/profile/` |
| Tabla única `urbanmove-profiles` (`PROFILE#`, `PROCESSED#` con TTL 30 d) y escrituras condicionales/transaccionales | `infrastructure/out/persistence/` |
| Validación síncrona de `homeZoneId` contra `zones` (timeout 3 s, 3 intentos con *backoff* y *jitter*, propagación de JWT y `X-Correlation-Id`) | `infrastructure/out/zones/HttpZoneCatalog.java` + `infrastructure/http/RequestContextHolder.java` |
| Consumo idempotente de `UserRegistered` desde `profiles-queue` (+ `profiles-dlq`) con soporte de lápida previa | `infrastructure/in/events/` (`EventTranslator`, `SqsEventConsumer`) |
| Verificación JWT (`401`/`403` y distinción `Caller.Human` \| `Caller.Service`), validación estricta de `PATCH` y RFC 7807 | `infrastructure/in/http/` (`TokenVerifier`, `RequestParser`, `ProfilesHttpApi`) |
| Health check operativo en paralelo ($\le 2\text{ s}$; `dynamodb` crítico, `sqs` y `zones` no críticos) | `infrastructure/health/` |

## reservations: reservas de vehículos con anti-doble reserva y expiración (bloque A)

`reservations` (puerto local `8093`, contrato [`docs/contracts/openapi/reservations.yaml`](../docs/contracts/openapi/reservations.yaml), arquitectura [`docs/architecture/reservations-rides.md`](../docs/architecture/reservations-rides.md), [ADR-007](../docs/adr/ADR-007-reservas-sin-doble-reserva.md)) gestiona el ciclo de vida de las reservas (`ACTIVE → CANCELLED | EXPIRED | CONVERTED`) con ventana configurable mediante `RESERVATION_TTL_MINUTES` (defecto `15` min; p. ej. `2` min en pruebas de humo) y ventana histórica de listado admin `LIST_HISTORY_DAYS` (defecto `90` días), expiración perezosa en lecturas y comandos, barrido periódico invocado por la Lambda `lambdas/reservation-expiration` (regla EventBridge `rate(1 minute)` → `POST /reservations/expirations` con token `svc-reservation-expiration` y DLQ `reservation-expiration-dlq`; detalle en [`docs/architecture/reservation-expiration.md`](../docs/architecture/reservation-expiration.md)), publicación por outbox en SNS (`VehicleReserved`, `ReservationCancelled`, `ReservationExpired`) y consumo idempotente de `RideStarted` y `RideFinished` desde `reservations-queue` (+ `reservations-dlq`). Sigue la estructura hexagonal de referencia ([ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada automáticamente por `ArchitectureBoundariesTest`; los límites de tamaño y forma, por `StyleRulesTest`.

| Pieza | Dónde está |
|---|---|
| Agregado sellado `Reservation` (`ActiveReservation` \| `CancelledReservation` \| `ExpiredReservation` \| `ConvertedReservation`), `VehicleHold` (`ActiveHold` \| `EmptyHold`) y `CancellationReason` (bloqueo de `SYSTEM_COMPENSATION:` para usuarios) | `architecture/model/reservation/`, `architecture/model/vehicle/` |
| Casos de uso (creación con pre-expiración en línea, cancelación, consultas, hold privado, barrido acotado bajo 3 s con cuarentena `BROKEN_HOLDS`) y reglas componibles `RideStartedRule` (Strategy/OCP, R1–R5 + guarda A1) | `architecture/usecases/{reservation,expiration,events}/` |
| Tabla única `urbanmove-reservations` (`RESERVATION#`, `VEHICLE#HOLD`, `USER#HOLD` sin TTL `expiresAt`, `VEHICLE#RIDE` TTL 24 h, `RIDE_ENDED#` TTL 7 d, `IDEMPOTENCY#` TTL 24 h, `OUTBOX#`, `PROCESSED#`, índices `gsi1`, `gsi2` y `gsi3` diario) | `infrastructure/out/persistence/` |
| Transacciones atómicas (`TX-CREATE`, `TX-CANCEL`, `TX-EXP`, `TX-RIDE-STARTED`, `TX-RIDE-FINISHED` con respaldo lápida) y reintento acotado ante `TransactionConflict` | `infrastructure/out/persistence/` (`DynamoReservationWriter`, `DynamoExpirationWriter`, `DynamoRideEventWriter`) + `transaction/TransactionRetrier.java` |
| Validación síncrona de disponibilidad contra `availability` (timeout 3 s, 3 intentos con *backoff* y *jitter*, propagación de JWT y `X-Correlation-Id`) | `infrastructure/out/availability/HttpAvailabilityCatalog.java` + `infrastructure/http/context/RequestContextHolder.java` |
| Envelopes `VehicleReserved`, `ReservationCancelled`, `ReservationExpired` y relé de outbox a SNS cada 5 s | `infrastructure/out/events/` (`EventEnvelopes`, `SnsOutboxPublisher`) |
| Consumidor idempotente de `RideStarted` y `RideFinished` desde `reservations-queue` (long polling, ACK selectivo y derivación a `reservations-dlq`) | `infrastructure/in/events/` (`SqsEventConsumer`, `EventTranslator`, `RideEventDispatcher`) |
| API HTTP Javalin 7, validación acumulada RFC 7807, `TokenVerifier` (`POST /reservations/expirations` acepta rol `admin` incluido `svc-reservation-expiration`) | `infrastructure/in/http/` |
| Health check operativo en paralelo ($\le 2\text{ s}$; `dynamodb` crítico, `sns`, `sqs` y `availability` no críticos) y composición manual | `infrastructure/health/`, `infrastructure/config/ReservationsApplication.java` |

## rides: ciclo de vida de viajes y tarificación preliminar (bloque A)

`rides` (puerto local `8094`, contrato [`docs/contracts/openapi/rides.yaml`](../docs/contracts/openapi/rides.yaml), arquitectura [`docs/architecture/reservations-rides.md`](../docs/architecture/reservations-rides.md)) gestiona el ciclo de vida de los viajes (`ACTIVE → FINISHED`), garantiza un único viaje activo por usuario y por vehículo, vincula automáticamente reservas activas del propio usuario al iniciar sin `reservationId`, valida la zona de destino contra `zones`, calcula la duración con `Clock` y el coste preliminar con `RidePricingStrategy` (D6, `BIKE` `0.50 + 0.10/min`, `SCOOTER` `1.00 + 0.17/min`, minutos redondeados hacia arriba `ceil`, `BigDecimal` a 2 decimales `HALF_UP` en `EUR`), permite el cierre administrativo por `admin` y publica `RideStarted` y `RideFinished` en SNS mediante outbox transaccional. Sigue la estructura hexagonal de referencia ([ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada automáticamente por `ArchitectureBoundariesTest`; los límites de tamaño y forma, por `StyleRulesTest`.

| Pieza | Dónde está |
|---|---|
| Agregado sellado `Ride` (`ActiveRide` \| `FinishedRide`), con `RideDetails` y `RideCompletion`, y sus eventos | `architecture/model/ride/lifecycle/` |
| Estrategia `RidePricingStrategy` (OCP/D6), `PerMinutePricingStrategy` con una `PerMinuteTariff` por tipo de vehículo, y `Money` | `architecture/model/ride/pricing/` |
| Casos de uso `StartRideUseCase` (idempotencia previa sin llamadas externas, validación de reserva/hold y disponibilidad), `FinishRideUseCase` (dueño o `admin`), `GetRideUseCase` y `ListRidesUseCase`; todos rechazan tokens de servicio y releen el estado antes de devolver un conflicto genérico | `architecture/usecases/ride/{start,finish}/`, `architecture/usecases/ride/`, `architecture/usecases/IdempotencyCheck.java` |
| Tabla única `urbanmove-rides` (`RIDE#`, candados `VEHICLE#RIDE` y `USER#RIDE`, `IDEMPOTENCY#` TTL 24 h, `OUTBOX#`, índices `gsi1` para `STATUS#ACTIVE`/`OUTBOX` y `gsi2` por `USER#`) | `infrastructure/out/persistence/` |
| Transacciones atómicas (`TX-START`, `TX-FINISH` con bloqueo optimista) y traducción de `CancellationReasons`, con `clientRequestToken` y reintento ante `TransactionConflict` y `TransactionInProgress` | `infrastructure/out/persistence/DynamoRideWriter.java`, `infrastructure/out/persistence/transaction/` |
| Clientes HTTP síncronos contra `reservations`, `availability` y `zones` (timeout 3 s por intento con cuerpo incluido, plazo total de 5 s, 3 intentos con *backoff* y *jitter* solo en transitorios, propagación de JWT y `X-Correlation-Id`) | `infrastructure/http/client/`, `infrastructure/out/{reservations,availability,zones}/` |
| Envelopes `RideStarted` y `RideFinished` y relé de outbox a SNS cada 5 s | `infrastructure/out/events/` (`EventEnvelopes`, `SnsOutboxPublisher`) |
| API HTTP Javalin 7, validación acumulada RFC 7807, `TokenVerifier` y `RideResponse` (`ActiveRide` / `FinishedRide`) | `infrastructure/in/http/{access,parsing,answer}/` |
| Health check operativo en paralelo ($\le 2\text{ s}$; `dynamodb` crítico, `sns`, `reservations`, `availability` y `zones` no críticos) y composición manual | `infrastructure/health/`, `infrastructure/config/RidesApplication.java` |

## incidents: incidencias y relé a maintenance (bloque A)

`incidents` (puerto local `8095`, contrato [`docs/contracts/openapi/incidents.yaml`](../docs/contracts/openapi/incidents.yaml), arquitectura [`docs/architecture/incidents.md`](../docs/architecture/incidents.md)) guarda las incidencias de los usuarios (`OPEN → IN_PROGRESS → RESOLVED`, o `REJECTED` desde las dos primeras) y pide la orden a `maintenance` en segundo plano, sin que el usuario espere. No publica ni consume eventos y rechaza los tokens de servicio (`svc-*`) con `403`. Sigue la estructura hexagonal de referencia ([ADR-008](../docs/adr/ADR-008-estructura-hexagonal-de-referencia.md)), verificada automáticamente por `ArchitectureBoundariesTest`.

| Pieza | Dónde está |
|---|---|
| Jerarquías selladas `Incident` (`Open`, `InProgress`, `Resolved`, `Rejected`) y `MaintenanceRelay` (`Pending`, `Linked`, `Failed`, `NotApplicable`), con sus estados anidados, y `RetryPolicy` del relé (5 intentos, espera exponencial con jitter completo) | `architecture/model/{incident,relay}/` |
| Casos de uso: reportar, consultar y listar, acciones del técnico y envío de los relés pendientes | `architecture/usecases/{incident,action,relay}/` |
| Tabla única `urbanmove-incidents` (`INCIDENT#`, `RELAY#`, `IDEMPOTENCY#` con TTL 24 h, `gsi1` por estado y para el relé, `gsi2` por usuario) y transacciones que guardan juntas la incidencia, su relé y la clave de idempotencia | `infrastructure/out/persistence/` |
| Consulta síncrona del vehículo en `availability` (hasta 3 llamadas de 3 s en un plazo total de 5 s, con el JWT del usuario) | `infrastructure/out/availability/` |
| Apertura de la orden en `maintenance` con `Idempotency-Key` fija por incidencia y token `svc-incidents`; un `409 active-order-exists` enlaza la orden existente | `infrastructure/out/maintenance/`, `infrastructure/security/ServiceTokenIssuer.java` |
| Barrido de los relés vencidos cada 5 s | `infrastructure/in/scheduling/RelayScheduler.java` |
| API HTTP Javalin 7, validación acumulada RFC 7807 y `TokenVerifier` | `infrastructure/in/http/` |
| Health check en paralelo ($\le 2\text{ s}$; `dynamodb` crítico, `availability` y `maintenance` no críticos) y composición manual | `infrastructure/health/`, `infrastructure/config/IncidentsApplication.java` |

## Arrancar en local

Desde la raíz del repo:

```bash
cp .env.example .env     # rellena JWT_SECRET (y HOST_UID/HOST_GID si `id -u`/`id -g` != 1000)
docker compose up -d --build
docker compose ps        # localstack y los servicios deben estar "healthy"
curl localhost:8082/health      # availability
curl localhost:8083/health      # zones
curl localhost:8084/health      # maintenance
curl localhost:8088/health      # history
curl localhost:8089/health      # analytics
curl localhost:8091/health      # identity
curl localhost:8092/health      # profiles
curl localhost:8093/health      # reservations
curl localhost:8094/health      # rides
curl localhost:8095/health      # incidents
bash infra/local/smoke/user-flow.sh          # flujo de usuario de principio a fin
bash infra/local/smoke/maintenance-app-flow.sh   # login del técnico y uso a través del nginx de maintenance-app
bash infra/local/smoke/reservation-flow.sh   # flujo de reservas y expiración automática
bash infra/local/smoke/incident-flow.sh      # incidencias y relé a maintenance (para y arranca maintenance)
```

LocalStack crea al arrancar el tópico `urbanmove-domain-events` y una cola por consumidor, con su DLQ y su filtro por `eventType` (`infra/local/localstack/init-aws.sh`). Para ver los mensajes que recibe una cola:

```bash
docker compose exec localstack awslocal sqs receive-message   --queue-url http://localhost:4566/000000000000/availability-queue
```

## Decisiones provisionales

- **Formato del JWT**: HS256 con secreto compartido y roles en el claim `roles`. Lo cierra el bloque A; si cambia, solo se toca el constructor de `JwtVerifier`.
- **Publicación de eventos**: zones no publica eventos; el modelo para publicar es `maintenance`.
- **Base de datos**: todos los servicios usan DynamoDB, una tabla por servicio (ADR-005).
- **LocalStack 4.14.0**: la misma versión fijada en la práctica 4; las versiones 2026.x necesitan cuenta (`LOCALSTACK_AUTH_TOKEN`).
