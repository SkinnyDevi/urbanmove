# Servicio `profiles` (Perfiles, Preferencias y Baja Lógica)

Bloque A. Código en [`services/profiles/`](../../services/profiles) y contrato REST en [`docs/contracts/openapi/profiles.yaml`](../contracts/openapi/profiles.yaml) (puerto local `8092`).

Es un microservicio independiente (`AGENTS.md` §2, [ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-005](../adr/ADR-005-dynamodb-y-outbox.md) y [ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md)) encargado de gestionar los datos personales, preferencias y la baja lógica de los usuarios de UrbanMove. **No valida credenciales ni emite tokens JWT** (responsabilidad exclusiva de `identity`): verifica el JWT HS256 recibido en la frontera HTTP y traduce sus claims a `Caller` (`Human` o `Service`).

* **Eventos consumidos:** `UserRegistered` desde `profiles-queue` (suscrita a `urbanmove-domain-events` con `RawMessageDelivery = true` y filtro `eventType = ["UserRegistered"]`, respaldada por `profiles-dlq` con `maxReceiveCount = 3`).
* **Eventos publicados:** ninguno.
* **Integración síncrona:** `GET /zones/{zoneId}` contra `zones` al actualizar `homeZoneId` en `PATCH /profiles/me`, propagando `Authorization` y `X-Correlation-Id` mediante `RequestContextHolder`, con timeout de 3 s y hasta 3 intentos con *backoff* exponencial y *jitter* completo.

---

## Secuencias Principales

### 1. Ingesta asíncrona de `UserRegistered` y derivación a DLQ

```mermaid
sequenceDiagram
    participant BUS as SNS urbanmove-domain-events
    participant Q as SQS profiles-queue
    participant C as SqsEventConsumer + EventTranslator
    participant UC as ApplyUserRegisteredUseCase
    participant DDB as DynamoDB urbanmove-profiles
    participant DLQ as SQS profiles-dlq

    BUS->>Q: UserRegistered (RawMessageDelivery)
    Q->>C: Long polling (waitTimeSeconds = 20)
    C->>C: Extraer correlationId al MDC y validar JSON
    alt Evento no consumido (p. ej. VehiclePurchased)
        C-->>Q: Log INFO + ACK (deleteMessage)
    else JSON roto o payload invalido
        C-->>Q: Log WARN sin ACK -> DLQ tras 3 recepciones
        Q->>DLQ: Redrive (maxReceiveCount = 3)
    else UserRegistered valido
        C->>UC: execute(Command)
        UC->>DDB: GetItem consistente PROCESSED#eventId
        alt Ya procesado (duplicado)
            DDB-->>UC: exists = true
            C-->>Q: Log INFO "Duplicate event ignored" + ACK
        else No procesado aun
            UC->>DDB: GetItem consistente PROFILE#userId
            alt Existe lapida DELETED o perfil ACTIVE
                UC->>DDB: PutItem condicional PROCESSED#eventId (TTL 30 dias)
                C-->>Q: Log INFO sin sobrescribir ni resucitar PII + ACK
            else Perfil inexistente
                UC->>DDB: TransactWriteItems (PROCESSED#eventId + PROFILE#userId)
                alt Perfil creado
                    DDB-->>UC: Created
                    C-->>Q: Log INFO + ACK
                else Duplicado concurrente (PROCESSED# existente)
                    DDB-->>UC: DuplicateEvent
                    C-->>Q: Log INFO "Duplicate event ignored" + ACK
                else Carrera con lapida o perfil concurrente (PROFILE# existente)
                    DDB-->>UC: ProfileAlreadyExists -> releer PROFILE# + markProcessed
                    C-->>Q: Log INFO sin sobrescribir ni resucitar PII + ACK
                end
            end
        end
    end
```

### 2. Actualización parcial `PATCH /profiles/me` con validación en `zones`

```mermaid
sequenceDiagram
    participant APP as user-app
    participant API as ProfilesHttpApi + RequestContextHolder
    participant UC as UpdateMyProfileUseCase
    participant DDB as DynamoDB urbanmove-profiles
    participant Z as HttpZoneCatalog -> zones

    APP->>API: PATCH /profiles/me (JWT + X-Correlation-Id + version)
    API->>API: before -> MDC + RequestContext(Authorization, correlationId)
    API->>API: TokenVerifier + RequestParser (acumula todos los errores)
    API->>UC: execute(Command)
    UC->>DDB: GetItem consistente PROFILE#userId
    alt Perfil inexistente o DELETED o version obsoleta
        UC-->>API: 404 / 409 invalid-state-transition / 409 concurrent-update
    else Perfil ACTIVE con homeZoneId no nulo
        UC->>Z: checkExists(zoneId)
        Z->>Z: Leer Authorization y X-Correlation-Id de RequestContext
        alt 200 EXISTS
            Z-->>UC: EXISTS
            UC->>DDB: PutItem condicional (version = :expected AND status = ACTIVE)
            DDB-->>API: 200 Profile (version + 1)
        else 404 NOT_FOUND
            Z-->>API: 400 /problems/validation (homeZoneId)
        else 429 / 5xx / timeout tras 3 intentos
            Z-->>API: 503 /problems/dependency-unavailable (perfil intacto)
        end
    end
    API->>API: after -> limpiar MDC y RequestContextHolder
```

### 3. Baja lógica `DELETE /profiles/me` y lápida previa a `UserRegistered`

```mermaid
sequenceDiagram
    participant APP as user-app
    participant API as ProfilesHttpApi
    participant DEL as DeleteMyProfileUseCase
    participant EVT as ApplyUserRegisteredUseCase
    participant DDB as DynamoDB urbanmove-profiles

    APP->>API: DELETE /profiles/me (JWT user)
    API->>DEL: execute(Command)
    DEL->>DDB: GetItem PROFILE#userId -> NotFound
    DEL->>DDB: PutItem condicional lapida DELETED sin PII (attribute_not_exists)
    DDB-->>API: 204 No Content (con X-Correlation-Id)

    Note over EVT,DDB: Llega mas tarde el evento UserRegistered retrasado
    EVT->>DDB: GetItem PROFILE#userId -> Profile.Deleted
    EVT->>DDB: PutItem condicional PROCESSED#eventId (TTL 30 dias)
    EVT-->>EVT: IgnoredDeleted (ACK sin resucitar PII)

    Note over APP,DDB: Consultas posteriores
    APP->>API: GET /profiles/me -> 404 /problems/not-found
    APP->>API: PATCH /profiles/me -> 409 /problems/invalid-state-transition
```

---

## Arquitectura Hexagonal (`ADR-008`)

El módulo adopta la estructura de referencia definida en [ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md) y verificada automáticamente por `ArchitectureBoundariesTest`:

| Zona / Paquete | Componentes principales | Responsabilidad |
|---|---|---|
| `architecture/model/` | `Profile` (`Active` \| `Deleted`, `Action`), `ProfilePatch`, `PatchField` (`NonNull`, `Unchanged`, `Clear`, `Set`), `UserId`, `EmailAddress`, `FullName`, `PhoneNumber`, `VehicleType`, `ZoneId`, `Caller` (`Human` \| `Service`), `Role`, `RoleSet`, `ServiceId`, `ParseResult`, `TransitionResult` | Núcleo de dominio puro (`java.*` únicamente). Los estados ilegales son irrepresentables en compilación (`Profile.Deleted` carece de campos PII). |
| `architecture/ports/in/` | `profile/` (`GetMyProfile`, `UpdateMyProfile`, `DeleteMyProfile`, `GetProfileByUserId`), `events/` (`ApplyUserRegistered`) | Casos de uso ofrecidos con comandos y resultados sellados. |
| `architecture/ports/out/` | `Lookup`, `persistence/` (`ProfileReader`, `ProfileWriter`, `ProcessedEvents`), `zones/` (`ZoneCatalog`) | Puertos segregados sin detalles de transporte ni SDK. |
| `architecture/usecases/` | `profile/*UseCase`, `events/ApplyUserRegisteredUseCase` | Orquestación de negocio, autorización de `Caller.Human`, bloqueo optimista, lápida preventiva y reintento acotado en bajas concurrentes. |
| `infrastructure/in/` | `http/` (`ProfilesHttpApi`, `ProfileHandlers`, `RequestParser`, `ProfileResponse`, `TokenVerifier`, `ApiProblem`), `events/` (`EventTranslator`, `SqsEventConsumer`) | Adaptadores primarios HTTP (Javalin 7) y SQS. Aislados de `infrastructure/out/` y `infrastructure/health/`. |
| `infrastructure/out/` | `persistence/` (`ProfilesTable`, `ProfileItems`, `DynamoProfileReader`, `DynamoProfileWriter`, `DynamoProcessedEvents`), `zones/` (`HttpZoneCatalog`) | Adaptadores secundarios en correspondencia 1-a-1 con `architecture/ports/out/`. |
| `infrastructure/health/` | `HealthCheck`, `ProbeResult`, `DynamoDbHealthCheck`, `SqsHealthCheck`, `ZonesHealthCheck`, `HealthCheckHandler` | Comprobaciones operativas ejecutadas en paralelo con plazo total acotado ($\le 2\text{ s}$, inferior al `--timeout=3s` del `Dockerfile`): `dynamodb` crítico; `sqs` y `zones` no críticos. |
| `infrastructure/http/`, `aws/`, `logging/`, `config/` | `RequestContext`, `RequestContextHolder`, `AwsClients`, `StartupWait`, `JsonLogEncoder`, `ServiceConfig`, `ProfilesApplication` | Soporte técnico, propagación síncrona de contexto, logs JSON y raíz de composición sin framework DI. |

---

## Tratamiento de Mensajes y Respuestas HTTP

### Mensajes SQS (`profiles-queue`)

| Caso | Acción en DynamoDB | Log | ¿ACK (`deleteMessage`)? |
|---|---|---|---|
| `UserRegistered` nuevo | `TransactWriteItems`: escribe `PROCESSED#<eventId>` y `PROFILE#<userId>` (`ACTIVE`, `version = 1`, `notificationsEnabled = true`) | `INFO` `"Profile created from UserRegistered"` | Sí |
| `UserRegistered` duplicado (mismo `eventId`) | Sin cambios (evita sobrescribir ediciones posteriores del usuario) | `INFO` `"Duplicate event ignored"` | Sí |
| `UserRegistered` cuando ya existe lápida `DELETED` | Registra `PROCESSED#<eventId>` sin tocar `PROFILE#<userId>` ni resucitar PII | `INFO` `"Profile already deleted, UserRegistered ignored without resurrecting PII"` | Sí |
| `UserRegistered` cuando ya existe perfil `ACTIVE` | Registra `PROCESSED#<eventId>` sin sobrescribir el perfil | `INFO` `"Profile already exists, UserRegistered ignored"` | Sí |
| Otro evento válido (p. ej. `VehiclePurchased`) | Ninguna | `INFO` `"Event not consumed by profiles, ignored"` | Sí |
| JSON roto, `source` incorrecto o payload inválido | Ninguna | `WARN` con `messageId` y `attempt` | **No** → `profiles-dlq` tras 3 intentos |
| Error transitorio de DynamoDB | Ninguna | `WARN` con `messageId` y `attempt` | **No** → reintento SQS / `profiles-dlq` |

### Errores HTTP (RFC 7807 `application/problem+json` con `correlationId`)

| Código | `type` | Cuándo se devuelve |
|---|---|---|
| `400` | `/problems/validation` | JSON inválido, campos desconocidos, `version < 1`, `null` en `fullName` o `notificationsEnabled`, formato inválido de campos/path o `homeZoneId` inexistente en `zones`. Todos los errores de validación se acumulan juntos en `errors[]`. |
| `401` | `/problems/unauthorized` | Falta `Authorization: Bearer ...`, firma HS256 inválida, JWT caducado o `sub` que no coincide con `usr-*` ni `svc-*`. |
| `403` | `/problems/forbidden` | Token válido sin ningún rol oficial, rol no permitido para la ruta, o token de servicio (`svc-*`) intentando acceder a `/profiles/me` o `/profiles/{userId}`. |
| `404` | `/problems/not-found` | Perfil aún no proyectado en `/profiles/me` o `/profiles/{userId}`, o perfil en estado `DELETED` consultado desde `GET /profiles/me`. |
| `409` | `/problems/concurrent-update` | La `version` enviada en `PATCH /profiles/me` no coincide con la versión persistida. |
| `409` | `/problems/invalid-state-transition` | `PATCH /profiles/me` sobre un perfil en estado `DELETED` (`currentState: "DELETED"`, `action: "UPDATE_PROFILE"`). |
| `503` | `/problems/dependency-unavailable` | `zones` no respondió tras los 3 intentos al validar `homeZoneId`; el perfil queda intacto y se puede reintentar con la misma `version`. |
| `500` | `/problems/internal` | Error interno inesperado (sin exponer detalles técnicos). |

---

## Diseño de la Tabla DynamoDB (`urbanmove-profiles`)

Tabla única en modo `PAY_PER_REQUEST` con clave primaria simple `pk` (String) y TTL habilitado sobre `expiresAt` (sin GSIs):

| Tipo de ítem | `pk` | Atributos principales | TTL (`expiresAt`) |
|---|---|---|---|
| Perfil activo | `PROFILE#<userId>` | `userId`, `status = "ACTIVE"`, `email`, `fullName`, `notificationsEnabled` (bool), `version` (N), `createdAt`, `updatedAt`; opcionales: `phone`, `preferredVehicleType`, `homeZoneId` | No |
| Perfil dado de baja / lápida | `PROFILE#<userId>` | **Solo** `pk`, `userId`, `status = "DELETED"`, `version` (N), `createdAt`, `updatedAt`, `deletedAt` (**cero atributos PII**) | No |
| Evento procesado | `PROCESSED#<eventId>` | `pk`, `eventId`, `processedAt`, `expiresAt` | Sí (**30 días**) |

* **Consistencia:** las lecturas por clave (`DynamoProfileReader`, `DynamoProcessedEvents`) usan `consistentRead(true)`.
* **Atomicidad:** `createFromEvent` ejecuta `TransactWriteItems` con `PROCESSED#<eventId>` en el índice 0 y `PROFILE#<userId>` en el índice 1, reintentando hasta 3 veces con *jitter* (20–100 ms) y log `WARN` ante `TransactionConflict` antes de inspeccionar `PROCESSED#` y `PROFILE#`. Si persiste tras agotar los reintentos, el mensaje SQS no recibe ACK y se reintenta automáticamente.
* **Bloqueo optimista:** `update` y `deleteActive` usan `PutItem` condicional con `version = :expected AND #status = :active`.

---

## Reprocesamiento de la DLQ (`profiles-dlq`)

Ante un fallo en el consumo (escenario de fallo 2 de `AGENTS.md` §6.4), los mensajes que fallan 3 veces se mueven automáticamente a `profiles-dlq`. Una vez corregida la causa o inspeccionado el mensaje malformado, se reprocesan con `start-message-move-task`:

```bash
# Local (LocalStack)
docker compose exec localstack awslocal sqs start-message-move-task \
  --source-arn arn:aws:sqs:us-east-1:000000000000:profiles-dlq \
  --destination-arn arn:aws:sqs:us-east-1:000000000000:profiles-queue

# AWS Academy
aws sqs start-message-move-task \
  --source-arn arn:aws:sqs:<region>:<account-id>:profiles-dlq \
  --destination-arn arn:aws:sqs:<region>:<account-id>:profiles-queue
```

---

## Variables de Entorno (`ServiceConfig`)

| Variable | Por defecto | Obligatoria | Propósito |
|---|---|---|---|
| `PORT` | `8080` | No | Puerto HTTP interno del contenedor (`8092` mapeado en `docker-compose.yml`). |
| `AWS_REGION` | `us-east-1` | No | Región AWS para DynamoDB y SQS. |
| `AWS_ENDPOINT_URL` | *(vacía)* | No | Endpoint de LocalStack (`http://localstack:4566`); vacío en AWS. |
| `DYNAMODB_TABLE` | `urbanmove-profiles` | No | Nombre de la tabla DynamoDB propia del servicio. |
| `DYNAMODB_CREATE_TABLE` | `false` | No | `true` en local para autocrear la tabla y activar el TTL; `false` en AWS (gestionado por Terraform). |
| `EVENTS_QUEUE_URL` | — | **Sí** | URL de la cola SQS `profiles-queue`. |
| `SQS_WAIT_SECONDS` | `20` | No | Segundos de *long polling* en SQS (`0..20`). |
| `ZONES_URL` | — | **Sí** | URL base HTTP del servicio `zones` (p. ej. `http://zones:8080`). |
| `JWT_SECRET` | — | **Sí** | Clave compartida HS256 ($\ge 32$ caracteres y $\ge 32$ bytes UTF-8). Redactada en `ServiceConfig.toString()`. |

---

## Recursos Necesarios para A-17 (Terraform / AWS Academy)

Para desplegar `profiles` en AWS Academy Learner Lab cumpliendo `AGENTS.md` §8 (uso exclusivo de `LabRole`, sin NAT Gateway y tamaño mínimo), el módulo Terraform de A-17 debe provisionar:

1. **Tabla DynamoDB `urbanmove-profiles`:**
   * `billing_mode = "PAY_PER_REQUEST"`
   * Clave primaria `hash_key = "pk"` (`S`), sin índices secundarios globales (GSIs).
   * TTL habilitado sobre `attribute_name = "expiresAt"`.
2. **Colas SQS y suscripción SNS:**
   * `profiles-dlq`: cola estándar de mensajes fallidos.
   * `profiles-queue`: cola estándar con `redrive_policy` apuntando a `profiles-dlq` (`maxReceiveCount = 3`) y `visibility_timeout_seconds = 30`.
   * Suscripción SNS al tópico `urbanmove-domain-events` con protocolo `sqs`, `raw_message_delivery = true` y política de filtro `{"eventType": ["UserRegistered"]}`.
3. **Servicio ECS Fargate (`profiles`):**
   * Tamaño mínimo: `cpu = 256`, `memory = 512`, puerto de contenedor `8080`.
   * `execution_role_arn` y `task_role_arn` referenciando exclusivamente `data.aws_iam_role.lab_role.arn` (`LabRole`).
   * Despliegue en subred pública con `assign_public_ip = true` (sin NAT Gateway) y Security Group restrictivo (entrada solo desde ALB / red interna en puerto `8080`; salida hacia DynamoDB, SQS y `zones`).
   * Health check del contenedor / Target Group sobre `GET /health` (`200 OK`).
4. **Variables de entorno y secretos en la Task Definition:**
   * `PORT = "8080"`, `AWS_REGION`, `DYNAMODB_TABLE = "urbanmove-profiles"`, `DYNAMODB_CREATE_TABLE = "false"`, `SQS_WAIT_SECONDS = "20"`.
   * `EVENTS_QUEUE_URL` (URL de `profiles-queue`), `ZONES_URL` (endpoint interno de `zones`).
   * `JWT_SECRET` inyectado de forma segura (Secrets Manager / SSM Parameter Store o variable sensible, nunca en texto plano en el repositorio).
