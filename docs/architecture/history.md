# Servicio `history` (Proyección Histórica Independiente)

Bloque C. Código en [`services/history/`](../../services/history) y contrato REST en [`docs/contracts/openapi/history.yaml`](../contracts/openapi/history.yaml) (puerto local `8088`).

Es un microservicio independiente (`AGENTS.md` 1.1.3) que construye y expone una proyección histórica **estrictamente de solo lectura** por REST. Consume de forma asíncrona los **12 eventos suscritos** en `history-queue` (`SNS urbanmove-domain-events` → `SQS history-queue` con DLQ `history-dlq`) y persiste de manera atómica e idempotente en su propia tabla DynamoDB (`urbanmove-history`, ADR-001 / ADR-005). No publica ningún evento de dominio.

---

## Flujo de Ingesta y Consulta

```mermaid
sequenceDiagram
    participant BUS as SNS urbanmove-domain-events
    participant Q as SQS history-queue
    participant C as SqsEventConsumer + EventTranslator
    participant UC as RecordHistoryEventUseCase
    participant DDB as DynamoDB urbanmove-history
    participant DLQ as SQS history-dlq
    participant API as HistoryHttpApi (Javalin :8088)

    BUS->>Q: 12 eventos suscritos (RawMessageDelivery)
    Q->>C: Long polling (waitTimeSeconds = 20)
    C->>C: Validar envelope + extraer vehicle/user/ZoneRef
    alt Evento no suscrito (p. ej. UserRegistered)
        C-->>Q: Log INFO + ACK (borra mensaje)
    else JSON mal formado o payload inválido
        C-->>Q: Log WARN (sin ACK) -> DLQ tras maxReceiveCount = 3
    else Evento válido
        C->>UC: execute(IncomingHistoryEvent)
        UC->>DDB: TransactWriteItems (PROCESSED#eventId + EVENTS + VEHICLE# + USER#)
        alt Nuevo eventId
            DDB-->>UC: OK
            C-->>Q: ACK (borra mensaje)
        else Duplicado (ConditionalCheckFailed)
            UC-->>C: Log INFO "Duplicate event ignored"
            C-->>Q: ACK (borra mensaje)
        end
    end

    Note over API,DDB: Consultas REST de solo lectura (JWT + X-Correlation-Id)
    API->>DDB: GET /history/events, /vehicles/{id}, /users/{id}
    DDB-->>API: Página ordenada inversamente + nextCursor
```

---

## Implementación

### 1. Nuevo módulo `services/history/`

| Capa / Ruta | Ficheros implementados | Propósito |
|---|---|---|
| Build y contenedor | `services/history/pom.xml`, `services/history/Dockerfile`, `src/main/resources/logback.xml` | Módulo Maven Java 21 con `maven-shade-plugin` (`history.jar`, `Main-Class: com.urbanmove.history.HistoryApplication`), imagen multi-etapa `eclipse-temurin:21-jre-alpine` (`HEALTHCHECK` en `/health`) y logs JSON estructurados (`service: "history-service"`). |
| Raíz de composición | `HistoryApplication.java` | Inyección manual por constructor (sin framework DI): espera a DynamoDB (`StartupWait`), crea `urbanmove-history` si `DYNAMODB_CREATE_TABLE=true`, arranca Javalin y el hilo `sqs-consumer`, y gestiona el cierre ordenado. |
| `domain/` (puro, sin SDK/HTTP) | `HistoryEvent.java`, `HistoryEventType.java`, `VehicleId.java`, `UserId.java`, `ZoneId.java`, `ZoneRef.java` | Modelo inmutable, los 12 tipos oficiales (`HistoryEventType`), Value Objects validados (`^veh-[a-z0-9-]+$`, `^usr-[a-z0-9-]+$`, `^[a-z0-9-]+$`) y patrón Null Object `ZoneRef.NONE`. |
| `application/` y `port/` | `RecordHistoryEventUseCase.java`, `ListHistoryEventsUseCase.java`, `GetVehicleHistoryUseCase.java`, `GetUserHistoryUseCase.java`, `IncomingHistoryEvent.java`, `EventOutcome.java`, `DuplicateEventException.java`, `HistoryNotFoundException.java`, `port/HistoryEventReader.java`, `port/HistoryEventWriter.java`, `port/ProcessedEvents.java`, `port/HistoryQuery.java`, `port/HistoryPage.java` | Casos de uso desacoplados mediante puertos segregados (ISP/DIP), validaciones de ventana temporal (`from <= to`) y límites de página (`1..200`, por defecto `50`). |
| `infrastructure/dynamo/` | `HistoryTable.java`, `DynamoHistoryRepository.java` | Tabla única `(pk, sk)` `PAY_PER_REQUEST` con 3 GSIs dispersos (`gsi_zone`, `gsi_correlation`, `gsi_event_type`), proyección atómica en `TransactWriteItems`, enrutado al índice más selectivo, filtros combinados y paginación inversa con cursor Base64URL. |
| `infrastructure/events/` | `EventTranslator.java`, `SqsEventConsumer.java` | Capa anticorrupción para los 12 eventos suscritos (`VehicleRetired` → `ZoneRef.NONE`; `RelocationOrderCompleted` → múltiples `VEHICLE#`; `RelocationOrderCreated` → `vehicleId: null`), long polling SQS y propagación de `correlationId` al `MDC`. |
| `infrastructure/aws/`, `health/`, `logging/` | `ServiceConfig.java`, `AwsClients.java`, `StartupWait.java`, `DependencyHealthCheck.java`, `DynamoDbHealthCheck.java`, `SqsHealthCheck.java`, `JsonLogEncoder.java` | Timeouts explícitos AWS (`2 s` intento / `3 s` llamada), backoff exponencial con jitter al arranque, health checks (`dynamodb` crítico, `sqs` no crítico) y codificador JSON (`AGENTS.md` 6.2). |
| `interfaces/http/` | `HistoryHttpApi.java`, `HistoryHandlers.java`, `HistoryResponses.java`, `HealthCheckHandler.java`, `JwtVerifier.java`, `Role.java`, `ApiProblem.java` | Adaptador REST Javalin 7 alineado con `history.yaml`, verificación JWT HS256 (`user`, `maintenance`, `admin`), restricción `sub == userId` para rol `user` y errores RFC 7807 (`application/problem+json`) con `correlationId`. |
| Suite de tests (`src/test/`) | `DomainValueObjectsTest.java`, `InMemoryHistoryStore.java`, `RecordHistoryEventUseCaseTest.java`, `QueryHistoryUseCasesTest.java`, `EventTranslatorContractTest.java`, `HistoryOpenApiContractTest.java`, `DynamoHistoryRepositoryTest.java`, `HistoryTestSupport.java`, `HistoryIntegrationTest.java` | Cobertura completa de invariantes de dominio, casos de uso en memoria, contratos AsyncAPI/OpenAPI, repositorio DynamoDB y flujo extremo a extremo en LocalStack `4.14.0`. |

### 2. Ficheros existentes modificados

* [`services/pom.xml`](../../services/pom.xml): añadido `<module>history</module>`.
* [`docker-compose.yml`](../../docker-compose.yml): añadido el servicio `history` en el puerto `8088:8080`, conectado a `localstack`, `DYNAMODB_TABLE=urbanmove-history`, `DYNAMODB_CREATE_TABLE=true` y `EVENTS_QUEUE_URL=http://localstack:4566/000000000000/history-queue`.
* [`services/README.md`](../../services/README.md): documentada la sección de `history` y la comprobación `curl localhost:8088/health`.
* Eliminado `services/history/.gitkeep`.

*(Commits en `dev/felix` / `feat/history-service`: `83a265f`, `30a1a62`, `a20cc58`, `fc6d143`, `a214856`.)*

---

## Decisiones de diseño

| Tema | Decisión | Por qué |
|---|---|---|
| Diseño de tabla DynamoDB | Clave compuesta `(pk, sk)` donde `sk = <utcNanoseconds>#<eventId>` y 3 GSIs dispersos (`gsi_zone`, `gsi_correlation`, `gsi_event_type`) sobre el item `EVENTS`. | Evita `Scan`, garantiza orden cronológico inverso determinista (`scanIndexForward(false)`) con rango `from`/`to` exacto y evita duplicar entradas en los GSIs al no escribir `gsi*Pk` en los items `VEHICLE#` y `USER#`. |
| Idempotencia permanente | Item `pk = "PROCESSED#" + eventId`, `sk = "META"` escrito en la misma `TransactWriteItems` con `attribute_not_exists(#pk)`, **sin TTL**. | Garantiza que entregas repetidas de SQS o reprocesados históricos no generen registros duplicados (`DuplicateEventException` → log `INFO` `"Duplicate event ignored"` + ACK). |
| `ZoneRef.NONE` (`VehicleRetired`) | Se serializa como `zoneId: null` en JSON y **se omiten** `zoneId` y `gsiZonePk` en DynamoDB. | Cumple `history.yaml` y `docs/datamarts/README.md` §3: el índice disperso `gsi_zone` excluye automáticamente eventos sin zona única. |
| `RelocationOrderCompleted` | `vehicleId` es `null` en el `HistoryEvent`, pero `indexedVehicleIds` escribe una proyección en `VEHICLE#<id>` por cada vehículo en `payload.vehicleIds`. | Mantiene una única entrada global en `/history/events` (contrato `history.yaml`) a la vez que incluye la recolocación en la línea temporal `/history/vehicles/{vehicleId}` de cada vehículo movido. |
| Semántica de `404` vs `200 []` | `existsForVehicle` / `existsForUser` devuelven `404` solo si la entidad tiene **cero** eventos históricos; si tiene historial pero los filtros (`eventType`, `from`, `to`) no coinciden, devuelve `200` con `items: []`. | Distingue entidad inexistente de consulta sin resultados dentro de una línea temporal existente. |
| Control de acceso (RBAC) | `/history/events` y `/history/vehicles/{vehicleId}`: `maintenance`, `admin`. `/history/users/{userId}`: `admin` o `user` solo si `jwt.sub == userId` (`403` en caso contrario). | Evita fugas de datos entre usuarios finales y cumple la especificación de seguridad de `history.yaml`. |
| Aislamiento y pureza hexagonal | Cero imports entre servicios (`availability`, `analytics-ingestion`, etc.) y `domain/` sin dependencias técnicas (`Javalin`, `AWS SDK`, `Jackson`, `Nimbus`). | Cumple `AGENTS.md` §1.1.3 y §4. |

---

## Estado actual y verificaciones ejecutadas

Todas las comprobaciones se han ejecutado tras la última edición del código y han pasado sin fallos ni omisiones:

* **Suite completa de `services/history` (`mvn -o -Daether.syncContext.named.factory=noop -pl history test`):** **78 / 78 tests en verde** (`Failures: 0, Errors: 0, Skipped: 0`):
  * `DomainValueObjectsTest` (**32**): validación de `VehicleId`, `UserId`, `ZoneId`, `ZoneRef.NONE`, los 12 `HistoryEventType` y cotas de `HistoryQuery`.
  * `RecordHistoryEventUseCaseTest` (**6**): registro con `Clock`, supresión de duplicados previa y transaccional, `RelocationOrderCompleted` multi-vehículo, `RelocationOrderCreated` y `VehicleRetired` con `ZoneRef.NONE`.
  * `QueryHistoryUseCasesTest` (**4**): orden cronológico inverso, paginación, filtros combinados y distinción `404` vs `200 []`.
  * `EventTranslatorContractTest` (**15**): traducción de los 12 ejemplos oficiales AsyncAPI, descarte de eventos no suscritos (`UserRegistered`, `DemandHotspotDetected`) y rechazo de mensajes malformados.
  * `HistoryOpenApiContractTest` (**2**): validación en vivo de respuestas `200`, `400`, `401`, `403` y `404` frente a `docs/contracts/openapi/history.yaml` con `swagger-parser` + `networknt` Draft 2020-12.
  * `DynamoHistoryRepositoryTest` (**6**): pruebas directas contra DynamoDB en LocalStack `4.14.0` (transacción atómica, idempotencia, GSIs dispersos, rango nanosegundo, paginación y cursores manipulados).
  * `HistoryIntegrationTest` (**13**): flujo completo `SNS → history-queue → DynamoDB → REST`, 12 eventos, `history-dlq` tras 3 intentos fallidos, eventos no suscritos ignorados sin ir a DLQ, RBAC, `X-Correlation-Id` en éxito/error y *long polling*.
* **Validador de contratos (`tools/contract-validator`):** **86 / 86 tests en verde** (`OpenApiContractsTest`: 46, `ContractValidatorTest`: 40).
* **Empaquetado fat JAR:** `mvn -o -Daether.syncContext.named.factory=noop -pl history -DskipTests package` genera `services/history/target/history.jar` con `Main-Class: com.urbanmove.history.HistoryApplication`.
* **Validación de Compose:** `docker compose config -q` válido (código de salida `0`).
* **Auditoría de arquitectura:** `0` imports cruzados entre servicios y `domain/` libre de librerías de infraestructura.

---

## Reprocesar la DLQ y configuración

### Reprocesar `history-dlq` (escenario de fallo 2)

```bash
# Local (LocalStack)
docker compose exec localstack awslocal sqs start-message-move-task \
  --source-arn arn:aws:sqs:us-east-1:000000000000:history-dlq \
  --destination-arn arn:aws:sqs:us-east-1:000000000000:history-queue
```

### Variables de entorno (`ServiceConfig`)

| Variable | Por defecto | Para qué |
|---|---|---|
| `PORT` | `8080` | Puerto HTTP del servicio (`8088` mapeado en `docker-compose.yml`) |
| `AWS_REGION` | `us-east-1` | Región AWS |
| `AWS_ENDPOINT_URL` | *(vacía)* | Endpoint de LocalStack (`http://localstack:4566`); vacío en AWS |
| `DYNAMODB_TABLE` | `urbanmove-history` | Tabla DynamoDB propia del servicio |
| `DYNAMODB_CREATE_TABLE` | `false` | `true` en local para autocrear tabla e índices; `false` en AWS (Terraform) |
| `EVENTS_QUEUE_URL` | *(obligatoria)* | URL de `history-queue` |
| `SQS_WAIT_SECONDS` | `20` | Segundos de *long polling* en SQS (`0..20`) |
| `JWT_SECRET` | *(obligatoria)* | Clave compartida HS256 ($\ge 32$ bytes), nunca incluida en logs |
