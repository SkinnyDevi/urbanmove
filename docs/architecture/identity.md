# Servicio `identity` (Cuentas de Acceso, Autenticación y Roles)

Bloque A. Código en [`services/identity/`](../../services/identity) y contrato REST en [`docs/contracts/openapi/identity.yaml`](../contracts/openapi/identity.yaml) (puerto local `8091`, contenedor `8080`).

Gestiona las cuentas de acceso de UrbanMove, verifica credenciales con **PBKDF2-HMAC-SHA512** ($\ge 210\,000$ iteraciones, OWASP), emite **JWT HS256** válidos durante 8 horas (`expiresIn: 28800`) con los roles oficiales (`user`, `maintenance`, `admin`) y administra roles de cuentas humanas. Sigue estrictamente la estructura hexagonal de referencia definida en **[ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md)** (`architecture/{model, ports, usecases}` + `infrastructure/{in, out, health, config}`), posee su propia tabla DynamoDB (`urbanmove-identity`, [ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md)) y publica `UserRegistered` en SNS mediante el patrón *outbox* transaccional ([ADR-005](../adr/ADR-005-dynamodb-y-outbox.md)). No almacena datos de perfil de usuario (propiedad exclusiva de `profiles`) ni consume eventos del bus.

---

## Flujos Principales

### 1. Registro de usuario y outbox transaccional (`POST /auth/register`)

```mermaid
sequenceDiagram
    participant C as Cliente (user-app)
    participant API as IdentityHttpApi + RegisterUserHandler
    participant UC as RegisterUserUseCase
    participant DDB as DynamoDB urbanmove-identity
    participant PUB as SnsOutboxPublisher
    participant SNS as SNS urbanmove-domain-events

    C->>API: POST /auth/register (Idempotency-Key, X-Correlation-Id)
    API->>API: verifyOptionalHeader (401 si Authorization inválida) + RequestParser
    API->>UC: execute(Command)
    UC->>DDB: GetItem IDEMPOTENCY#<key> (ConsistentRead)
    alt Clave ya existente
        DDB-->>UC: IdempotencyRecord
        alt Mismo fingerprint
            UC->>DDB: GetItem USER#<resourceId>
            UC-->>API: Replayed(account) -> 200 OK
        else Fingerprint distinto
            UC-->>API: IdempotencyKeyReused -> 409 /problems/idempotency-key-reused
        end
    else Registro nuevo
        UC->>UC: PBKDF2-HMAC-SHA512(password) + ActiveAccount.register()
        UC->>DDB: TransactWriteItems (USER#, EMAIL#, IDEMPOTENCY# + TTL 24h, OUTBOX#)
        alt Éxito atómico
            DDB-->>UC: OK
            UC->>PUB: dispatch([UserRegistered]) (best-effort)
            PUB->>SNS: Publish(envelope, attr eventType=UserRegistered)
            PUB->>DDB: DeleteItem OUTBOX#<eventId>
            Note over PUB,SNS: Si SNS falla, el relé cada 5 s reintenta desde gsi1=OUTBOX
            UC-->>API: Created(active) -> 201 Created + Location: /users/{userId}
        else Fallo IDEMPOTENCY# (evaluado ANTES que EMAIL#)
            UC->>DDB: Releer IDEMPOTENCY# -> Replayed (200) o Reused (409)
        else Fallo EMAIL#
            UC-->>API: EmailAlreadyRegistered -> 409 /problems/email-already-registered
        end
    end
```

### 2. Inicio de sesión y emisión de JWT (`POST /auth/login`)

```mermaid
sequenceDiagram
    participant C as Cliente
    participant API as IdentityHttpApi + AuthenticateUserHandler
    participant UC as AuthenticateUserUseCase
    participant DDB as DynamoDB urbanmove-identity
    participant SEC as Pbkdf2PasswordHasher + NimbusTokenIssuer

    C->>API: POST /auth/login {email, password}
    API->>UC: execute(Command)
    UC->>DDB: GetItem EMAIL#<email> -> GetItem USER#<userId>
    alt Email inexistente o cuenta DELETED
        UC->>SEC: verifyDummy(password) (trabajo PBKDF2 constante)
        UC-->>API: InvalidCredentials -> 401 /problems/invalid-credentials
    else Cuenta ACTIVE
        UC->>SEC: verify(password, passwordHash) (tiempo constante)
        alt Contraseña incorrecta
            UC-->>API: InvalidCredentials -> 401 /problems/invalid-credentials
        else Contraseña válida
            UC->>SEC: issue(account, now) -> JWT HS256 (sub, roles, iat, exp=+28800s)
            UC-->>API: Authenticated(token, account) -> 200 OK
        end
    end
```

### 3. Baja lógica, borrado de PII y reutilización del correo (`DELETE /auth/me`)

```mermaid
sequenceDiagram
    participant C as Cliente (user-app)
    participant API as IdentityHttpApi + DeleteCurrentUserHandler
    participant UC as DeleteCurrentUserUseCase
    participant DDB as DynamoDB urbanmove-identity

    Note over C: Orden obligatorio en user-app: 1) DELETE /profiles/me, 2) DELETE /auth/me
    C->>API: DELETE /auth/me (JWT humano con rol user)
    API->>UC: execute(Command(Caller.Human))
    UC->>DDB: GetItem USER#<userId> (ConsistentRead)
    alt Ya en estado DELETED
        UC-->>API: AlreadyDeleted -> 204 No Content (preserva deletedAt)
    else Estado ACTIVE
        UC->>DDB: TransactWriteItems: Put USER# (DELETED, sin email/passwordHash) + Delete EMAIL#<email>
        DDB-->>UC: OK
        UC-->>API: Deleted -> 204 No Content (sin cuerpo + X-Correlation-Id)
    end
    Note over C,DDB: El correo queda liberado para registrarse de nuevo bajo otro userId; GET /auth/me y login devuelven 401
```

### 4. Administración de roles (`PUT /users/{userId}/roles`)

```mermaid
sequenceDiagram
    participant A as Admin (humano)
    participant API as IdentityHttpApi + UpdateUserRolesHandler
    participant UC as UpdateUserRolesUseCase
    participant DDB as DynamoDB urbanmove-identity

    A->>API: PUT /users/{userId}/roles {roles} (JWT)
    API->>API: TokenVerifier -> Caller.Human | Caller.Service
    API->>UC: execute(Command(caller, userId, roles))
    alt Caller.Service (svc-*) o sin rol admin
        UC-->>API: Forbidden -> 403 /problems/forbidden
    else Caller.Human con rol admin
        UC->>DDB: GetItem USER#<userId>
        alt Cuenta DELETED
            UC-->>API: InvalidState(DELETED, UPDATE_ROLES) -> 409 /problems/invalid-state-transition
        else Cuenta ACTIVE
            UC->>DDB: PutItem USER# (condition: version = :expected AND status = ACTIVE)
            alt Éxito
                UC-->>API: Updated(active) -> 200 OK (aplica en nuevos JWT)
            else Conflicto de versión
                UC-->>API: ConcurrentUpdate -> 409 /problems/concurrent-update
            end
        end
    end
```

---

## Endpoints, Errores y Reglas de Seguridad

Todos los errores se devuelven en formato **RFC 7807** (`application/problem+json`) con `type`, `title`, `status`, `detail`, `instance` y `correlationId`. Todas las respuestas incluyen la cabecera `X-Correlation-Id`.

| Método y ruta | Autorización | Respuestas de éxito | Errores y reglas clave |
|---|---|---|---|
| `GET /health` | Público | `200 UP` | `503 DOWN` si `dynamodb` (crítico) falla. `sns` es no crítico: si cae, sigue devolviendo `200 UP` gracias al *outbox*. El cuerpo expone solo `UP`/`DOWN`; el motivo se registra en `WARN`. |
| `POST /auth/register` | Público (`Authorization` opcional validada si llega) | `201 Created` (`Location: /users/{userId}`), `200 OK` (repetición idempotente) | `400 /problems/validation` (errores acumulados, rechaza campos desconocidos, exige `Idempotency-Key` UUID), `401 /problems/unauthorized` (`Invalid or expired Authorization header.`), `409 /problems/email-already-registered`, `409 /problems/idempotency-key-reused`. |
| `POST /auth/login` | Público | `200 OK` (`LoginResponse`: JWT HS256 `Bearer`, `expiresIn: 28800`) | `400 /problems/validation`, `401 /problems/invalid-credentials` (respuesta **idéntica** para email desconocido, contraseña incorrecta o cuenta `DELETED` + trabajo PBKDF2 *dummy* anti-enumeración). |
| `GET /auth/me` | `user`, `maintenance`, `admin` | `200 OK` (`UserAccount`) | `401 /problems/unauthorized` (JWT ausente/inválido/caducado, token de servicio `svc-*` o cuenta `DELETED`), `403 /problems/forbidden` (token sin ningún rol oficial), `404 /problems/not-found`. |
| `DELETE /auth/me` | Humano con rol `user` | `204 No Content` (cuerpo vacío, idempotente) | `401 /problems/unauthorized`, `403 /problems/forbidden` (tokens `svc-*` o sin rol `user`), `404 /problems/not-found`, `409 /problems/last-admin` (si la cuenta tiene rol `admin` y es el último administrador humano activo). Borra `EMAIL#`, elimina `email` y `passwordHash`, y preserva `deletedAt` en repeticiones. |
| `GET /users` | Humano con rol `admin` | `200 OK` (`UserAccountPage` con `nextCursor`) | `400 /problems/validation` (`role`, `status`, `limit` `1..200`, `cursor` inválido), `401`, `403 /problems/forbidden` (incluidos tokens `svc-*` aunque lleven rol `admin`, comprobado antes de validar la entrada). |
| `GET /users/{userId}` | Humano con rol `admin` | `200 OK` (`UserAccount`, incluidas cuentas `DELETED` con `email: null` para auditoría) | `400 /problems/validation`, `401`, `403 /problems/forbidden` (rechaza `svc-*` antes de validar la entrada), `404 /problems/not-found`. |
| `PUT /users/{userId}/roles` | Humano con rol `admin` | `200 OK` (`UserAccount` con los roles reemplazados) | `400 /problems/validation` (`roles`, `roles[i]`), `401`, `403 /problems/forbidden` (rechaza `svc-*` antes de validar la entrada), `404 /problems/not-found`, `409 /problems/invalid-state-transition` (`currentState: DELETED`, `action: UPDATE_ROLES`), `409 /problems/concurrent-update`, `409 /problems/last-admin` (no se puede retirar el rol `admin` al último administrador humano activo). |

> **Protección del último administrador humano activo:** El ítem atómico `META#ACTIVE_ADMINS` mantiene en DynamoDB el recuento fuertemente consistente de cuentas activas con rol `admin`. Toda creación, alta de rol `admin`, retirada de rol `admin` o baja lógica (`DELETE /auth/me`) de una cuenta administradora actualiza este contador dentro de la misma `TransactWriteItems`; las retiradas/bajas exigen `activeAdminCount > 1`, devolviendo `409 /problems/last-admin` (incluso bajo concurrencia simultánea entre dos administradores) para impedir que el sistema quede sin administración. *Suposición operativa:* el contador carece de *backfill* automático y asume tablas creadas con esta versión (lo cual se cumple siempre en LocalStack y en AWS Academy con `terraform destroy` por sesión); si una tabla heredada careciera del ítem o se borrara manualmente, el fallo es seguro (*fail-closed*: las retiradas/bajas de administradores devuelven `409` sin dejar el sistema sin administración).

> **Política estricta de hashes de contraseña:** `Pbkdf2PasswordHasher` únicamente genera y acepta el formato `pbkdf2_sha512$<iteraciones>$<salBase64>$<hashBase64>` con **PBKDF2-HMAC-SHA512**, sal de 16 bytes, clave derivada de 32 bytes y $\ge 210\,000$ iteraciones (OWASP). No se aceptan algoritmos heredados más débiles.

> **Huella de idempotencia del registro:** El `fingerprint` guardado en `IDEMPOTENCY#<uuid>` se calcula como SHA-256 de `email` + `fullName` y excluye deliberadamente la contraseña en texto plano para no persistir ni derivar material dependiente de la contraseña fuera de `USER#`. Repetir el registro con la misma `Idempotency-Key`, mismo `email` y mismo `fullName` devuelve `200 OK` con la cuenta original sin modificar su hash.

> **Higiene de secretos y logs:** Nunca se registran cuerpos de petición, contraseñas en claro, hashes ni tokens JWT. `ServiceConfig.toString()`, `SeedConfig.toString()`, `NewPassword.toString()`, `RawPassword.toString()`, `PasswordHash.toString()` y `AccessToken`/`LoginResponse.toString()` redactan siempre los valores sensibles.

---

## Diseño de la Tabla DynamoDB (`urbanmove-identity`)

Tabla única en modo `PAY_PER_REQUEST` con clave de partición `pk` (`S`), índice secundario global `gsi1` (`gsi1pk` `S`, `gsi1sk` `S`, proyección `ALL`) y TTL habilitado en `expiresAt` (`N`, segundos epoch UTC):

| Tipo de ítem | `pk` | `gsi1pk` | `gsi1sk` | TTL (`expiresAt`) | Propósito y atributos clave |
|---|---|---|---|---|---|
| Cuenta activa | `USER#<userId>` | `STATUS#ACTIVE` | `<createdAtIsoUtcMs>#<userId>` (p. ej. `2026-11-15T10:30:00.000Z#usr-…`) | — | `userId`, `email`, `passwordHash`, `roles` (`L`), `status: ACTIVE`, `version` ($\ge 1$), `createdAt`, `updatedAt`. |
| Cuenta dada de baja | `USER#<userId>` | `STATUS#DELETED` | `<createdAtIsoUtcMs>#<userId>` (p. ej. `2026-11-15T10:30:00.000Z#usr-…`) | — | `userId`, `roles` (`L`), `status: DELETED`, `version`, `createdAt`, `updatedAt`, `deletedAt`. **Omite `email` y `passwordHash`** (sin PII). |
| Candado de email | `EMAIL#<email>` | — | — | — | `userId`. Garantiza unicidad atómica del correo en `TransactWriteItems`; se borra atómicamente en `DELETE /auth/me` con condición `userId = :userId`. |
| Idempotencia | `IDEMPOTENCY#<uuid>` | — | — | 24 h | `operation`, `fingerprint` (SHA-256 de `email` + `fullName`), `resourceId`. En `TransactionCanceledException` se comprueba **antes** que `EMAIL#`. |
| Outbox | `OUTBOX#<eventId>` | `OUTBOX` | `<occurredAtIsoUtcMs>#<eventId>` (p. ej. `2026-11-15T10:30:00.000Z#<uuid>`) | — | `eventId`, `eventType`, `correlationId`, `envelope` (JSON `UserRegistered`). Se borra al confirmar `sns:Publish`; el relé consulta `gsi1` cada 5 s. |
| Contador de admins activos | `META#ACTIVE_ADMINS` | — | — | — | `activeAdminCount` (`N`). Actualizado atómicamente en `TransactWriteItems` al crear/sembrar cuentas con `admin`, añadir/retirar el rol `admin` (`ConditionExpression: activeAdminCount > :one`) o dar de baja cuentas `[user, admin]`. |

> **Contención transaccional (`TransactionConflict`):** `TransactionRetrier` reintenta hasta 3 veces con *jitter* (20–100 ms) y log `WARN` cuando DynamoDB cancela una transacción por `TransactionConflict`. Si se agotan los reintentos bajo contención extrema, la excepción llega al manejador global y devuelve `500 /problems/internal`; el cliente puede reintentar de forma segura con la misma `Idempotency-Key`.

---

## Estructura del Código (ADR-008)

| Zona / Paquete | Ficheros | Responsabilidad |
|---|---|---|
| `architecture/model/` | `account/` (con `lifecycle/`), `credential/`, `access/`, `IdFormat`, `ParseResult`, `TransitionResult` | Agregado sellado `UserAccount` (`ActiveAccount \| DeletedAccount`), VOs con validación única y `Caller` (`Human \| Service`). Cero dependencias técnicas. |
| `architecture/ports/{in,out}/` | `in/{account,authentication,administration,seeding}` y `out/{persistence,security,events,seeding}` | Contratos de entrada y puertos segregados de salida (`Lookup` sellado, sin `Optional`). |
| `architecture/usecases/` | `account/`, `authentication/`, `administration/`, `seeding/`, `IdempotencyCheck`, `IdempotentRequest`, `OutgoingEvents`, `RegistrationPreparer` | Orquestación de negocio; `RegistrationPreparer` prepara el alta para el registro y la siembra; `DeleteCurrentUserUseCase` reintenta hasta 5 veces conflictos optimistas. |
| `infrastructure/in/http/` | `IdentityHttpApi`, `IdentityRoutes`, `access/`, `answer/`, `endpoint/` (un handler por puerto de entrada), `parsing/` | Adaptador HTTP Javalin 7, validación acumulada, restricción `HUMAN_ADMIN`/`HUMAN_USER` en `beforeMatched` (`403` antes de `400`) y verificación JWT (sin importar `infrastructure/out`, `health` ni `config`). |
| `infrastructure/out/` | `persistence/`, `security/`, `events/`, `seeding/` | Espejo 1-a-1 de `ports/out`: DynamoDB (`IdentityTable` con el esquema, `IdentityTableSetup` con su creación local), `Pbkdf2PasswordHasher` (PBKDF2-HMAC-SHA512) + `EncodedHash` (formato guardado), `NimbusTokenIssuer`, `EventEnvelopes`, outbox (`OutboxStore` en DynamoDB, `SnsOutboxPublisher` en SNS, `OutboxRelay` para los reintentos) y `JsonUserSeedSource`. |
| `infrastructure/health/` | `HealthCheck`, `ProbeResult`, `HealthCheckHandler`, `probe/` (`DynamoDbHealthCheck`, `SnsHealthCheck`) | Sondas ejecutadas en paralelo con timeout individual y total acotado ($\le 2\text{ s}$, por debajo del `HEALTHCHECK` de 3 s, ADR-008 D8). |
| `infrastructure/{aws,logging,security,config}/` | `AwsClients`, `StartupWait`, `JsonLogEncoder`, `CorrelationScope`, `JwtSecretPolicy`, `ServiceConfig` (`AwsConfig`, `SeedConfig`, `Environment`), `AwsResources`, `OpenedResources`, `Persistence`, `DemoUserSeeding`, `HttpAssembly`, `IdentityApplication` | Clientes AWS con timeouts (`2 s`/`3 s`), backoff al arranque, logs JSON, política común `JwtSecretPolicy` ($\ge 32$ chars/bytes) y raíz de composición manual. |
| Recursos y contenedor | `Dockerfile`, `resources/logback.xml`, `resources/seed/users.json` | Imagen multi-etapa `eclipse-temurin:25-jre-alpine`, usuario no root `app`, `HEALTHCHECK` y semilla sin contraseñas. |

---

## Variables de Entorno (`ServiceConfig`)

| Variable | Obligatoria | Por defecto | Descripción |
|---|---|---|---|
| `PORT` | No | `8080` | Puerto HTTP del contenedor (`8091` en `docker-compose.yml`). |
| `AWS_REGION` | No | `us-east-1` | Región AWS para DynamoDB y SNS. |
| `AWS_ENDPOINT_URL` | No | *(vacía)* | Endpoint de LocalStack (`http://localstack:4566`); vacía en AWS. |
| `DYNAMODB_TABLE` | No | `urbanmove-identity` | Nombre de la tabla DynamoDB exclusiva del servicio. |
| `DYNAMODB_CREATE_TABLE` | No | `false` | `true` solo en desarrollo local; `false` en AWS (provisionada por Terraform). |
| `EVENTS_TOPIC_ARN` | **Sí** | — | ARN del tópico SNS `urbanmove-domain-events`. |
| `OUTBOX_RELAY_SECONDS` | No | `5` | Intervalo en segundos del relé periódico de eventos pendientes en `OUTBOX#` (configurable a `3600` en tests deterministas). |
| `JWT_SECRET` | **Sí** | — | Clave HS256 compartida ($\ge 32$ caracteres y $\ge 32$ bytes UTF-8). Redactada en logs. |
| `SEED_USERS_FILE` | No | `classpath:seed/users.json` | Ruta (`classpath:` o sistema de ficheros) del JSON de cuentas demo (sin contraseñas). |
| `SEED_USERS_PASSWORD` | No | *(vacía)* | Contraseña común para sembrar las 3 cuentas demo en el arranque. Si falta o está vacía, la siembra se omite con `WARN`. Redactada en logs. |

---

## Recursos Necesarios para A-17 (Terraform / AWS Academy)

Para desplegar `identity` en AWS Academy Learner Lab respetando las restricciones de `AGENTS.md` §8:

1. **Tabla DynamoDB (`aws_dynamodb_table`):**
   - Nombre: `urbanmove-identity`, `billing_mode = "PAY_PER_REQUEST"`.
   - Atributos: `pk` (`S`), `gsi1pk` (`S`), `gsi1sk` (`S`); `hash_key = "pk"`.
   - GSI `gsi1`: `hash_key = "gsi1pk"`, `range_key = "gsi1sk"`, `projection_type = "ALL"`.
   - TTL habilitado en `attribute_name = "expiresAt"`.
2. **Servicio ECS Fargate (`aws_ecs_task_definition` + `aws_ecs_service`):**
   - Tamaño mínimo: `cpu = "256"`, `memory = "512"`.
   - Roles IAM: `execution_role_arn` y `task_role_arn` apuntando exclusivamente a `data.aws_iam_role.lab_role.arn` (`LabRole`, sin crear roles nuevos).
   - Red: subredes públicas con `assign_public_ip = true` y Security Group restrictivo en puerto `8080` (**sin NAT Gateway**).
   - *Health check* de contenedor/ALB sobre `GET /health` (puerto `8080`, `200 OK`).
3. **Permisos de bus de eventos (SNS):**
   - Publicación (`sns:Publish`) y comprobación de salud (`sns:GetTopicAttributes`) sobre el tópico `urbanmove-domain-events` (cubiertos por `LabRole`).
4. **Variables de entorno y secretos de la tarea ECS:**
   - Variables planas: `PORT=8080`, `AWS_REGION`, `DYNAMODB_TABLE=urbanmove-identity`, `DYNAMODB_CREATE_TABLE=false`, `EVENTS_TOPIC_ARN=<arn-urbanmove-domain-events>`, `SEED_USERS_FILE=classpath:seed/users.json`.
   - Secretos (inyectados mediante variables sensibles de Terraform / SSM Parameter Store o Secrets Manager, nunca en claro en el repositorio): `JWT_SECRET` (obligatorio, $\ge 32$ caracteres/bytes) y `SEED_USERS_PASSWORD` (opcional, solo en entornos de demostración).
