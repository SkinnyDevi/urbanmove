# Plan del Bloque A · Usuarios y transacciones

> **Para personas y agentes de IA.** Este es el documento vivo del trabajo del bloque A: qué hay que hacer, con qué diseño, en qué orden y qué está hecho. Se actualiza **al cerrar cada tarea**.
>
> **Lectura obligatoria antes de tocar código:** [`AGENTS.md`](../AGENTS.md) (reglas) y [`docs/convenciones.md`](convenciones.md) (cómo se aplican aquí y qué copiar).

| | |
|---|---|
| **Alcance** | `identity`, `profiles`, `reservations`, `rides`, `incidents`, Lambda `reservation-expiration`, `user-app`, pruebas de carga con Locust, contratos REST (responsabilidad transversal) y documentación del bloque |
| **Fecha límite** | **Viernes 11 de diciembre de 2026**, código y documentación del bloque A. La entrega del proyecto es el lunes 14 (plan del equipo) |
| **Criterio** | **Calidad primero, sin recortes ni atajos** ([convenciones §0](convenciones.md#0-principio-rector-la-calidad-va-primero)). Todas las piezas se hacen completas |
| **Punto de partida (6 dic)** | Nada implementado: las carpetas del bloque A solo tienen `.gitkeep`. Faltan también los contratos OpenAPI de A y el ADR-001 |

---

## 1. Cómo usar este documento (instrucciones para agentes)

1. Lee `AGENTS.md`, `docs/convenciones.md` y este plan enteros.
2. Elige la **primera tarea sin marcar** del [calendario](#7-calendario-y-seguimiento) cuyos prerrequisitos estén hechos. Antes de empezar, comprueba con `git log --all --oneline` y `git branch -a` que nadie la haya empezado.
3. **Contrato primero.** Las APIs y tablas de la [sección 4](#4-diseño-de-cada-pieza) son **propuestas**: una vez aprobado, el `.yaml` de `docs/contracts/` es la fuente de verdad. Si el diseño cambia, actualiza también este plan.
4. Cumple la [definición de terminado](convenciones.md#16-definición-de-terminado) completa. Al cerrar, marca la tarea `[x]` con la fecha y el *merge* en `develop`.
5. Si tocas algo de otro bloque (ver [sección 5](#5-cambios-fuera-del-bloque-a)), avisa en la revisión y espera la aprobación de su dueño antes del *merge* en `develop`.
6. Prohibido:
   - inventar eventos fuera del catálogo;
   - leer o escribir la tabla de otro servicio;
   - importar código de otro servicio;
   - escribir secretos en el repositorio;
   - cambiar el formato del JWT sin aprobación de todos.

---

## 2. Qué existe y se reutiliza

| Necesidad del bloque A | Copiar o seguir |
|---|---|
| Esqueleto del servicio (health, logs, RFC 7807, JWT, DynamoDB, tests) | [`services/zones`](../services/zones) y la guía de [`services/README.md`](../services/README.md) |
| Publicar eventos: outbox, `Idempotency-Key`, candados y versión en una transacción | [`services/maintenance`](../services/maintenance) (con la división de clases de la rama `dev/joel`) |
| Consumir eventos de forma idempotente | [`services/availability`](../services/availability), [`services/history`](../services/history) |
| Llamar a otro servicio con timeout y reintentos | [`HttpZoneCatalog`](../services/acquisitions/src/main/java/com/urbanmove/acquisitions/infrastructure/zones/HttpZoneCatalog.java) (acquisitions) |
| Lambda Java con token de servicio y `RetryPolicy` | [`lambdas/maintenance-detection`](../lambdas/maintenance-detection) |
| App TypeScript hexagonal con nginx como proxy | [`apps/maintenance-app`](../apps/maintenance-app) |
| Cola de `profiles` para `UserRegistered` | Ya creada en [`init-aws.sh`](../infra/local/localstack/init-aws.sh) (`profiles-queue` + DLQ) |
| Historial del usuario para la app | `GET /history/users/{userId}` de [`history.yaml`](contracts/openapi/history.yaml) (el rol `user` solo ve el suyo) |
| Datos coherentes con los data marts | [`Rules.java`](../tools/synthetic-generator/src/main/java/com/urbanmove/synthgen/Rules.java) del generador: tarifas y TTL de la reserva |

Los eventos de A (`UserRegistered`, `VehicleReserved`, `ReservationCancelled`, `ReservationExpired`, `RideStarted`, `RideFinished`) **ya tienen esquema** en [`docs/contracts/asyncapi`](contracts/asyncapi/README.md). Además, `availability`, `history` y `analytics-ingestion` ya los consumen, así que en cuanto A publique, el vehículo cambia de estado y el evento llega al historial y a S3 raw.

---

## 3. Decisiones de diseño

Estado de todas: **propuesta**. Se aprueban en la revisión de contratos (tarea A-05) antes del *merge* en `develop` y quedan recogidas en ADR-007 y en los README de contratos.

| # | Decisión | Cierra |
|---|---|---|
| **D1** | **JWT**: se mantiene el formato que ya usan todos (HS256 con `JWT_SECRET`, `sub`, `roles`, `iat`, `exp`) y lo emite `identity`, con una duración de 8 h (`expiresIn: 28800`, igual que `tools/dev-token`). **Tokens de servicio**: `sub = svc-<emisor>`, `roles = [admin]`, 15 min, firmados con `ServiceTokenIssuer`; los endpoints de administración de cuentas humanas (`identity` `/users*` y `profiles` `/profiles/{userId}`) rechazan `sub = svc-*` con `403`. Compromiso v1: secreto HS256 compartido (evolución futura a RS256/JWKS). Se documenta en `common.yaml` y en `docs/architecture/identity.md` | Decisión abierta 2 de [openapi/README](contracts/openapi/README.md#decisiones-abiertas) |
| **D2** | **Doble reserva y expiración perezosa**: `reservations` es quien decide qué reserva gana, sin bloqueo síncrono en `availability` (su contrato y el ADR-004 no cambian). <br>0) Lectura consistente previa de `IDEMPOTENCY#<key>` (devuelve `200` o `409` sin llamar a `availability`). <br>1) Expiración perezosa en línea: comprueba consistentemente `VEHICLE#<id>#HOLD` y `USER#<id>#HOLD` y, si alguno corresponde a una reserva vencida (`holdExpiresAt <= now`), la expira en una transacción `TX-EXP` separada (`expiredAt = holdExpiresAt`) despachando `ReservationExpired` antes de seguir. Las lecturas consistentes (`getReservation`, `getVehicleHold`, `listReservations`) proyectan `EXPIRED` sin mutar DynamoDB. <br>2) `GET /availability/vehicles/{id}` (timeout 3 s, reintentos): debe estar `AVAILABLE` (protege `batteryLow` y el orden de `VehicleState`); de ahí salen la zona y el tipo. <br>3) Una única `TransactWriteItems` con `RESERVATION#` (`holdExpiresAt` en texto ISO `S`, sin TTL numérico `expiresAt`), los candados `VEHICLE#<id>#HOLD` y `USER#<id>#HOLD` (`attribute_not_exists`, todo `Delete` condicionado a `reservationId = :id`), `ConditionCheck attribute_not_exists` sobre `VEHICLE#<id>#RIDE` (viaje en curso, con TTL defensivo de 24 h), `IDEMPOTENCY#` (con TTL `expiresAt` numérico) y `OUTBOX#VehicleReserved`. <br>La máquina de estados de `availability` queda como segunda barrera | Decisión abierta 1 de openapi/README y 2 de [vehicle-state-machine](architecture/vehicle-state-machine.md#decisiones-abiertas-para-revisar-en-grupo) |
| **D3** | **`ReservationExpired` lo publica `reservations`**, que es su `source` oficial en el esquema, conservando el `originCorrelationId` de creación de la reserva y `expiredAt = holdExpiresAt` determinista. La Lambda solo dispara el barrido periódico: EventBridge `rate(1 minute)` → `POST /reservations/expirations` (`maxBatchSize`, `hasMore`, consulta `gsi1sk <= "<now>#~"`) con token de servicio `svc-reservation-expiration`. Los fallos de ejecución de la Lambda van a `reservation-expiration-dlq` vía `aws_lambda_function_event_invoke_config` (`maximum_retry_attempts = 2`, `on_failure`), mientras `DeadLetterConfig` del target de EventBridge cubre solo fallos de entrega. Ninguna Lambda escribe en la base de datos de otro servicio operacional | Decisión abierta 1 de [asyncapi/README](contracts/asyncapi/README.md#decisiones-abiertas-para-revisar-en-grupo) |
| **D4** | **Conversión a viaje y seguimiento de viajes activos por evento**: `reservations` consume `RideStarted` y `RideFinished` en una cola nueva (`reservations-queue` + DLQ, consumidor idempotente). `RideStarted` evalúa reglas componibles (nunca `if/else` excluyente) solo si el evento no es obsoleto (comprueba `RIDE_ENDED#<rideId>` con `finishedAt <= reservedAt`, marcador más reciente, horizonte de 7 días y cotas `reservedAt <= startedAt + 30 s` (R3a) y `+ 5 s` (R4)): escribe `VEHICLE#<id>#RIDE` (`attribute_not_exists(pk) OR startedAt < :startedAt`, TTL defensivo `startedAt + 24 h` + `ConditionCheck` sin `RIDE_ENDED#<rideId>`, reintentando sin marcador si falla), añade `ConditionCheck attribute_not_exists` sobre `VEHICLE#<id>#HOLD` cuando está ausente para cerrar el hueco de serialización frente a `createReservation` concurrente, evalúa siempre `VEHICLE#<id>#HOLD` (convierte cualquier hold propio del usuario o compensa/expira el de otro usuario según `holdExpiresAt > startedAt`) y evalúa siempre `USER#<id>#HOLD` (compensa/expira reserva propia previa en otro vehículo `V1`). `RideFinished` escribe la lápida `RIDE_ENDED#<rideId>` (TTL 7 días en `expiresAt`, ≥ retención de `reservations-dlq`) e incluye siempre `Delete VEHICLE#<id>#RIDE` condicionado a `attribute_not_exists(pk) OR rideId = :id` (reintentando sin `Delete` solo si es de otro viaje) | — (consumidor nuevo de `RideStarted` y `RideFinished` en el catálogo; aprueba C) |
| **D5** | **Viaje sin reserva y cierre de ambas carreras residuales (5A y 5B).** Antes de empezar, `rides` comprueba `IDEMPOTENCY#<key>` y pregunta a `reservations` (`GET /reservations/vehicles/{vehicleId}/hold`, lectura consistente con expiración perezosa); si `heldByRequester == true` vincula automáticamente la `reservationId` propia. **Carrera 5A** (reserva creada antes de procesar `RideStarted`): `reservations` cancela la reserva afectada (y también cualquier reserva `ACTIVE` del propio usuario en otro vehículo `V1`) y publica `ReservationCancelled` con prefijo `SYSTEM_COMPENSATION:` en `reason` (prefijo rechazado con `400` en cancelaciones de usuario) y el `correlationId` del `RideStarted` para que `dm_users`/`dm_reservations` y `notifications` la distingan de una cancelación voluntaria. **Carrera 5B** (reserva creada después de procesar `RideStarted` mientras `availability` va retrasada): el `ConditionCheck` sobre `VEHICLE#<id>#RIDE` la rechaza con `409 /problems/vehicle-not-available` (`currentState: IN_USE`) | Carrera de la decisión abierta 3 de vehicle-state-machine |
| **D6** | **Tarifa** con `RidePricingStrategy` (Strategy) y un registro por `VehicleType`. Bici: 0,50 € + 0,10 €/min; patinete: 1,00 € + 0,17 €/min; minutos redondeados hacia arriba (`ceil`) e importe con `BigDecimal` a 2 decimales `HALF_UP`, la misma fórmula que el generador. **La ventana de reserva es de 15 min** (`RESERVATION_TTL_MINUTES`), aplicada de forma estricta con expiración perezosa + barrido cada 1 min | Coherencia con `dm_rides` y `dm_reservations` |
| **D7** | **Contraseñas** con PBKDF2-HMAC-SHA512 del JDK (sal aleatoria de 16 B, ≥ 210 000 iteraciones según OWASP y comparación en tiempo constante), sin dependencias nuevas. El login responde igual (`401 /problems/invalid-credentials`) a un email desconocido, una contraseña incorrecta o una cuenta dada de baja, para no revelar qué usuarios existen (compromiso explícito en v1: `POST /auth/register` sí devuelve `409 /problems/email-already-registered` al no haber verificación por correo). **Usuarios de demo** (user, técnico, admin) sembrados con la contraseña de `SEED_USERS_PASSWORD` en `.env`, nunca en el repositorio | AGENTS 8.5 |
| **D8** | **Incidencias → mantenimiento.** El catálogo no tiene evento de incidencias, así que `incidents` abre la orden con `POST /maintenance-orders`, en segundo plano y sin bloquear al usuario. Usa un relé persistente (`RELAY#<incidentId>` guardado en la misma transacción que la incidencia), `Idempotency-Key` = UUID derivado del `incidentId`, token `svc-incidents` y `RetryPolicy` acotada (máximo 5 intentos con *backoff* + *jitter*). `BREAKDOWN` y `LOCK_ISSUE` se envían como `BREAKDOWN`; `VANDALISM` como `VANDALISM`; `MISSING_VEHICLE` no abre orden (`NOT_APPLICABLE`). Un `409 active-order-exists` cuenta como éxito y enlaza la orden existente (si falta `existingOrderId`, consulta `GET /maintenance-orders?vehicleId=…`). Ante `4xx` no reintentables o tras agotar los 5 intentos, pasa al estado terminal `FAILED` con `maintenanceRelayAttempts`, `maintenanceRelayLastError` y log `ERROR`. **Cierre con el relé en `PENDING`:** si nunca se ha enviado, se cancela en la misma transacción y queda `NOT_APPLICABLE`; si se ha enviado alguna vez, continúa hasta `LINKED` o `FAILED`, porque la orden puede existir. Cerrar la incidencia nunca cancela la orden | — |
| **D9** | **Puertos locales**: identity 8091, profiles 8092, reservations 8093, rides 8094, incidents 8095, user-app 8096 | Tabla de puertos de openapi/README (confirmar con D) |

**Decisiones abiertas del bloque A** (se cierran en la revisión de contratos):

1. **Baja del perfil frente a la cuenta.** La baja lógica de `profiles` borra los datos personales, pero `identity` seguiría permitiendo el login, y no hay evento en el catálogo que lo avise. Opciones: (a) `identity` expone `DELETE /auth/me`, la app llama a los dos servicios en orden obligatorio (**1. `DELETE /profiles/me`**, **2. `DELETE /auth/me`**, ambos idempotentes) y cada uno da de baja lo suyo; (b) un evento nuevo, `UserDeleted`, que requiere aprobar el cambio del catálogo. Propuesta reflejada en los contratos (pendiente de aprobación en la revisión): **(a)**, porque no amplía el catálogo y cada servicio sigue siendo dueño de sus datos. `DELETE /profiles/me` escribe lápida `DELETED` incluso si llega antes que `UserRegistered`; `DELETE /auth/me` borra `EMAIL#<email>` y pone `email: null` (sin conservar PII y permitiendo un nuevo registro futuro con otro `userId`). Los JWT ya emitidos caducan en un máximo de 8 h en el resto de servicios sin estado, mientras `identity` bloquea al instante nuevos logins y `GET /auth/me` y `user-app` descarta el token.

---

## 4. Diseño de cada pieza

Todas las piezas siguen la [arquitectura de §4 de las convenciones](convenciones.md#4-arquitectura-de-un-microservicio) y los [tests de §11](convenciones.md#11-tests). Aquí solo va lo específico de cada una.

### 4.1 `identity` (puerto 8091)

- **Responsabilidad**: alta, login, emisión de JWT y gestión de roles. No guarda datos de perfil.
- **API (propuesta)**:

  | Operación | Roles | Notas |
  |---|---|---|
  | `POST /auth/register` | sin JWT | `Idempotency-Key`. Recibe `email`, `password` y `fullName` (solo para el evento). Crea la cuenta con rol `user` (`Location: /users/{userId}`) y publica `UserRegistered`. Devuelve `409 /problems/email-already-registered` si el email existe y `401` si llega una cabecera `Authorization` inválida |
  | `POST /auth/login` | sin JWT | `x-naturally-idempotent` (no cambia estado). Devuelve `{accessToken, tokenType, expiresIn, user}` o `401 /problems/invalid-credentials` |
  | `GET /auth/me` | todos | La cuenta autenticada (`401` si está `DELETED` o es `svc-*`, `403` si el token carece de roles oficiales) |
  | `DELETE /auth/me` | `user` | Baja lógica de la cuenta (`204` idempotente, borra `EMAIL#<email>` y pone `email: null`; `409 /problems/last-admin` si es el último administrador humano activo; decisión abierta 1, paso 2 tras `DELETE /profiles/me`) |
  | `GET /users` | `admin` (humano) | Paginado (`limit`/`cursor`), filtros `role` y `status`; rechaza `sub = svc-*` con `403` |
  | `GET /users/{userId}` | `admin` (humano) | Consulta individual (incluidas cuentas `DELETED` con `email: null`; destino real de `Location` en el alta); rechaza `sub = svc-*` con `403` |
  | `PUT /users/{userId}/roles` | `admin` (humano) | Idempotente por definición (`PUT`); `409` si cuenta `DELETED`, conflicto concurrente o intento de retirar `admin` al último administrador humano activo (`/problems/last-admin`); rechaza `sub = svc-*` con `403` |

- **Dominio**: estructura hexagonal de referencia ([ADR-008](adr/ADR-008-estructura-hexagonal-de-referencia.md)), agregado sellado `UserAccount` (`Active | Deleted`) con `EmailAddress` (normalizado), `RawPassword`/`NewPassword`, `PasswordHash` y `RoleSet` nunca vacío. Puertos `PasswordHasher` (adaptador PBKDF2-HMAC-SHA512, ≥ 210 000 iteraciones) y `TokenIssuer` (adaptador Nimbus).
- **Tabla** `urbanmove-identity`: `USER#<userId>`, `EMAIL#<email>` (candado de unicidad), `META#ACTIVE_ADMINS` (contador atómico de administradores activos), `IDEMPOTENCY#`, `OUTBOX#`; `gsi1` para el outbox y el listado.
- **Siembra**: los usuarios de demo pasan por el mismo caso de uso, que es idempotente y publica `UserRegistered`, así que `profiles` crea sus perfiles.
- **Tests específicos**:
  - dos altas simultáneas con el mismo email → una gana;
  - el login no distingue un email desconocido, una contraseña incorrecta ni una cuenta `DELETED`;
  - el token emitido lo aceptan los `JwtVerifier` de los demás servicios (mismo formato);
  - `DELETE /auth/me` borra `EMAIL#<email>`, pone `email: null` y permite volver a registrarse con ese email bajo un nuevo `userId`;
  - los tokens de servicio (`sub = svc-*`) reciben `403` en `/users`, `/users/{userId}` y `/users/{userId}/roles`;
  - `UserRegistered` cumple su esquema.

### 4.2 `profiles` (puerto 8092)

- **Responsabilidad**: datos y preferencias del usuario y su baja lógica. **No emite tokens.**
- **Consume** `UserRegistered` desde `profiles-queue` (consumidor idempotente) y crea el perfil.
- **API**:

  | Operación | Roles | Notas |
  |---|---|---|
  | `GET /profiles/me` | `user` | `404` si aún no se proyectó `UserRegistered` o si está en estado `DELETED` |
  | `PATCH /profiles/me` | `user` | `fullName`, `phone`, `preferredVehicleType`, `homeZoneId`, `notificationsEnabled`; bloqueo optimista con `version` (`409` si obsoleta o `DELETED`). `homeZoneId` se comprueba contra `zones` (`503` si cae) |
  | `DELETE /profiles/me` | `user` | Paso 1 de la baja (antes de `DELETE /auth/me`). Baja lógica idempotente (`204`): `deletedAt` y borrado de datos personales; escribe lápida `DELETED` si llega antes que `UserRegistered` |
  | `GET /profiles/{userId}` | `admin` (humano) | Incluye perfiles `DELETED` para auditoría; rechaza `sub = svc-*` con `403` |

- **Tabla** `urbanmove-profiles`: `PROFILE#<userId>`, `PROCESSED#<eventId>`. No publica eventos. `GET /health` marca solo `dynamodb` como crítico (`sqs` y `zones` no críticos).
- **Tests específicos**:
  - consumo idempotente de `UserRegistered` (duplicado ignorado sin sobrescribir cambios);
  - `PATCH /profiles/me` con `version` obsoleta → `409 /problems/concurrent-update`, sobre perfil `DELETED` → `409 /problems/invalid-state-transition`;
  - `homeZoneId` inexistente en `zones` → `400`, `zones` caído → `503 /problems/dependency-unavailable`;
  - `DELETE /profiles/me` antes de llegar `UserRegistered` escribe lápida `DELETED` y el `UserRegistered` posterior no resucita datos personales;
  - tokens de servicio (`sub = svc-*`) reciben `403` en `GET /profiles/{userId}`.

### 4.3 `reservations` (puerto 8093)

- **Agregado `Reservation`** (State): `ACTIVE → CANCELLED | EXPIRED | CONVERTED`. Registra `VehicleReserved`, `ReservationCancelled` y `ReservationExpired`.
- **API**:

  | Operación | Roles | Notas |
  |---|---|---|
  | `POST /reservations` `{vehicleId}` | `user` | `Idempotency-Key` (comprobada primero). Flujo de D2 con expiración perezosa y guarda `VEHICLE#<id>#RIDE` |
  | `GET /reservations/{reservationId}` | dueño, `maintenance`, `admin` | Lectura consistente con expiración perezosa (`expiresAt <= now` → `EXPIRED`) |
  | `GET /reservations` | `user` (las suyas), `admin` (con filtros) | Paginado (`limit`/`cursor`) sobre `gsi2` (`USER#<userId>`) y `gsi1` disperso |
  | `POST /reservations/{reservationId}/cancel` `{reason?}` | dueño | `Idempotency-Key`; si ya venció, expira en línea y devuelve `409` (`EXPIRED`) |
  | `GET /reservations/vehicles/{vehicleId}/hold` | todos | D5. Lectura consistente con expiración perezosa; indica si está apartado y si es por quien pregunta; nunca expone datos de otro usuario |
  | `POST /reservations/expirations` `{maxBatchSize?}` | `admin` (token de servicio) | `x-naturally-idempotent`. Expira por lotes (`expiredCount`, `reservationIds`, `hasMore`, `processedAt`) usando `gsi1sk <= "<now>#~"` y conservando `originCorrelationId` |

- **Consume** `RideStarted` y `RideFinished` (D4 y D5): mantiene `VEHICLE#<id>#RIDE` y `RIDE_ENDED#<rideId>`, convierte la reserva o la compensa con `reason` prefijado por `SYSTEM_COMPENSATION:` (también si el usuario tenía reserva en otro vehículo `V1`).
- **Tabla** `urbanmove-reservations`: `RESERVATION#`, `VEHICLE#<id>#HOLD`, `USER#<id>#HOLD`, `VEHICLE#<id>#RIDE`, `RIDE_ENDED#<rideId>`, `IDEMPOTENCY#`, `OUTBOX#`, `PROCESSED#`. `gsi1` disperso (`ACTIVE_EXPIRATIONS` solo para reservas `ACTIVE` + `OUTBOX`) y `gsi2` por usuario (`USER#<userId>` ordenado por `reservedAt`).
- **Errores nuevos**: `409 /problems/vehicle-not-available` (con `vehicleId` y `currentState` del enum `vehicleState`), `409 /problems/active-reservation-exists` (`existingReservationId`), `503 /problems/dependency-unavailable` (availability no responde). `GET /health` marca solo `dynamodb` como crítico.
- **Configuración**: `AVAILABILITY_URL`, `RESERVATION_TTL_MINUTES`, `EVENTS_TOPIC_ARN`, `EVENTS_QUEUE_URL`.
- **Tests específicos**:
  - N usuarios reservan el mismo vehículo a la vez → exactamente un `201`;
  - un usuario no puede tener dos reservas activas;
  - cancelar y expirar liberan los candados con borrado condicional `reservationId = :id` (un barrido tardío no borra un hold posterior);
  - expiración perezosa en `getReservation`, `getVehicleHold`, `listReservations`, `createReservation` y `cancelReservation` (`holdExpiresAt` en texto ISO `S`, sin colisión con TTL `expiresAt`);
  - una expiración simultánea a una cancelación → solo se aplica una;
  - `cancelReservation` rechaza con `400` cualquier `reason` que empiece por `SYSTEM_COMPENSATION:`;
  - `RideStarted` convierte cualquier hold propio del usuario en `vehicleId` (con independencia de `reservationId`);
  - compensación 5A con `ReservationCancelled` (`SYSTEM_COMPENSATION:`), incluso cuando `reservationId` de B ya estaba `EXPIRED`/`CANCELLED` y A reservó entremedias, y compensación de reserva propia en `V1` al iniciar viaje en `V2`;
  - marcador `VEHICLE#<id>#RIDE` bloquea la carrera 5B con `409 /problems/vehicle-not-available` (`currentState: IN_USE`), no se pisa por un `RideStarted` antiguo (`startedAt < :startedAt`), y se limpia atómicamente al llegar `RideFinished` (`attribute_not_exists(pk) OR rideId = :id`, sin marcador huérfano ante procesamiento simultáneo con 2 réplicas);
  - lápida `RIDE_ENDED#<rideId>` (TTL 7 días ≥ retención DLQ) tolera `RideFinished` antes o en paralelo a `RideStarted`;
  - un evento duplicado se ignora.

### 4.4 `reservation-expiration` (Lambda)

- El *handler* `RequestHandler<ScheduledEvent, …>` llama a `POST /reservations/expirations` con token `svc-reservation-expiration` y `RetryPolicy`, y registra cuántas reservas ha expirado.
- **Si falla**, lanza una excepción: el **servicio AWS Lambda** reintenta la invocación asíncrona (`maximum_retry_attempts = 2`) y después la envía a `reservation-expiration-dlq` mediante `aws_lambda_function_event_invoke_config` (`destination_config.on_failure`; en local, `put-function-event-invoke-config`). El `DeadLetterConfig` del target de EventBridge se mantiene solo para fallos de entrega (permisos o *throttling*). El reproceso se documenta en `docs/architecture/reservations-rides.md` y `docs/architecture/reservation-expiration.md`.
- **En local**: función `deploy_reservation_expiration` en `init-aws.sh` (`create-function`, `put-function-event-invoke-config --maximum-retry-attempts 2 --destination-config OnFailure=...`, `events put-rule --schedule-expression "rate(1 minute)"`, `put-targets` con `DeadLetterConfig`, `lambda add-permission`) y montar `lambdas/reservation-expiration/target` en `localstack`.
- **Comprobar el martes a primera hora** que LocalStack 4.14.0 dispara las reglas programadas. Si no lo hace, se documenta la limitación y en local la Lambda se prueba con el mismo `ScheduledEvent` invocado por `awslocal lambda invoke --cli-binary-format raw-in-base64-out`; en AWS la regla funciona igual.

### 4.5 `rides` (puerto 8094)

- **Agregado `Ride`** (State): `ACTIVE → FINISHED`. Registra `RideStarted` y `RideFinished`.
- **API**:

  | Operación | Roles | Notas |
  |---|---|---|
  | `POST /rides` `{vehicleId, reservationId?}` | `user` | `Idempotency-Key` (comprobada primero). Esquema `ActiveRide` en `201` y `oneOf [ActiveRide, FinishedRide]` en `200`; ver "Inicio" |
  | `POST /rides/{rideId}/finish` `{destinationZoneId, distanceKm?}` | dueño, `admin` | `Idempotency-Key`. `admin` permite cerrar viajes abandonados; devuelve `FinishedRide` (`preliminaryCost` obligatorio); ver "Fin" |
  | `GET /rides/{rideId}` | dueño, `maintenance`, `admin` | `oneOf [ActiveRide, FinishedRide]` |
  | `GET /rides` | `user` (los suyos), `maintenance`/`admin` (con filtros) | Paginado (`gsi2` por `USER#<userId>` y `gsi1` disperso para `STATUS#ACTIVE`) |

- **Inicio**:
  0. Comprobación previa consistente de `IDEMPOTENCY#<key>` (responde `200` o `409` sin llamar a `reservations` ni a `availability`).
  1. Con reserva: `GET /reservations/{id}` (debe ser del usuario, estar `ACTIVE` vigente y ser del mismo vehículo). Sin reserva: `GET …/hold` (no debe estar apartado por otro; si `heldByRequester == true`, vincula automáticamente la `reservationId` del propio usuario).
  2. `GET /availability/vehicles/{id}`: el tipo, la zona y el estado (`AVAILABLE`, o `AVAILABLE | RESERVED` con reserva propia verificada).
  3. Transacción con `RIDE#`, `VEHICLE#<id>#RIDE`, `USER#<id>#RIDE`, `IDEMPOTENCY#` y `OUTBOX#RideStarted` (`409 /problems/active-ride-exists` si choca el usuario; `409 /problems/vehicle-not-available` con `currentState` si choca el vehículo).
- **Fin**: la zona de destino se comprueba contra `zones`; la duración sale del `Clock`; el coste, de `RidePricingStrategy`. Se liberan los candados y se guarda `OUTBOX#RideFinished`. `GET /health` marca solo `dynamodb` como crítico.
- Las lecturas síncronas reenvían el JWT del usuario y el `X-Correlation-Id`, con timeout de 3 s y reintentos.
- **Tests específicos**:
  - reintento con la misma `Idempotency-Key` devuelve `200` sin llamar a `reservations` ni a `availability` (incluso con reserva ya `CONVERTED` o vehículo `IN_USE`);
  - vinculación automática de la reserva propia cuando se omite `reservationId` y `heldByRequester == true`;
  - un usuario no puede tener dos viajes activos;
  - un vehículo no puede estar en dos viajes;
  - no se puede usar la reserva de otro usuario;
  - `admin` puede finalizar un viaje abandonado (`POST /rides/{rideId}/finish`);
  - el coste de cada tipo coincide con el del generador;
  - `RideFinished` cumple su esquema con `preliminaryCost`.

### 4.6 `incidents` (puerto 8095)

- **Agregado `Incident`** (State): `OPEN → IN_PROGRESS | REJECTED`, `IN_PROGRESS → RESOLVED | REJECTED` (rechazar directamente desde `OPEN` evita abrir investigación en duplicados o falsas alarmas). Tipos: `BREAKDOWN`, `VANDALISM`, `LOCK_ISSUE`, `MISSING_VEHICLE`.
- **API**:

  | Operación | Roles | Notas |
  |---|---|---|
  | `POST /incidents` `{vehicleId, type, description, location?}` | `user` | `Idempotency-Key`. Expone `maintenanceOrderId`, `maintenanceRelayStatus` (`NOT_APPLICABLE \| PENDING \| LINKED \| FAILED`), `maintenanceRelayAttempts` y `maintenanceRelayLastError` |
  | `GET /incidents/{incidentId}` | dueño, `maintenance`, `admin` | — |
  | `GET /incidents` | `user` (las suyas), `maintenance`/`admin` (con filtros) | Paginado |
  | `POST /incidents/{incidentId}/start` | `maintenance`, `admin` | `Idempotency-Key` (`OPEN → IN_PROGRESS`) |
  | `POST /incidents/{incidentId}/resolve` `{resolution}` | `maintenance`, `admin` | `Idempotency-Key` (`IN_PROGRESS → RESOLVED`) |
  | `POST /incidents/{incidentId}/reject` `{reason}` | `maintenance`, `admin` | `Idempotency-Key` (`OPEN \| IN_PROGRESS → REJECTED`) |
  | `POST /incidents/{incidentId}/retry-relay` | `admin` | `Idempotency-Key` (`OPEN \| IN_PROGRESS` y `maintenanceRelayStatus: FAILED → PENDING`, reinicia `maintenanceRelayAttempts = 0` y reencola `RELAY#<incidentId>`) |

- El tipo y la zona del vehículo salen de `availability` al crear la incidencia (`GET /health` marca solo `dynamodb` como crítico). Relé a `maintenance` según D8 (reintentos acotados a 5, estado terminal `FAILED` y reencolado por contrato vía `/retry-relay`). No publica eventos (el catálogo está cerrado).
- **Tiempos del relé**: espera al azar entre 0 y un máximo que empieza en 30 s y se duplica (tope de 5 min), lease de 30 s por intento, barrido cada 5 s de hasta 10 relés y 8 s para terminar al cerrar el servicio. Consulta a `availability`: hasta 3 llamadas de 3 s en un plazo total de 5 s.
- **Cierre con el relé en `PENDING`** (D8): nunca enviado → `NOT_APPLICABLE` en la misma transacción; enviado alguna vez → continúa hasta `LINKED` o `FAILED`. La orden no se cancela.
- `POST /incidents` devuelve `503` si `availability` no responde o si otras escrituras simultáneas impiden guardar; en el segundo caso, con `Retry-After: 1`. Los tokens de servicio (`svc-*`) reciben `403` en toda la API, aunque lleven `admin`.
- **Tabla** `urbanmove-incidents`: `INCIDENT#`, `RELAY#`, `IDEMPOTENCY#`; `gsi1` por estado y para el relé, `gsi2` por usuario.
- **Tests específicos**:
  - rechazo directo `OPEN → REJECTED` sin pasar por `IN_PROGRESS`;
  - relé exitoso (`LINKED`), `MISSING_VEHICLE` (`NOT_APPLICABLE`), `409 active-order-exists` con y sin `existingOrderId` (fallback `GET /maintenance-orders?vehicleId=…`);
  - fallo `4xx` no reintentable → `FAILED` inmediato con log `ERROR`; fallo transitorio tras 5 intentos → `FAILED`;
  - `POST /incidents/{incidentId}/retry-relay` solo en incidencias `OPEN`/`IN_PROGRESS` con `FAILED`, reiniciando `maintenanceRelayAttempts = 0` (`409` si no está `FAILED` o si ya está `RESOLVED`/`REJECTED`).

### 4.7 `user-app` (puerto 8096)

- Misma estructura, cliente HTTP, seguridad y tests que `maintenance-app` ([convenciones §14](convenciones.md#14-apps-cliente-typescript)). nginx reenvía a `identity`, `profiles`, `reservations`, `rides`, `incidents`, `availability`, `zones` y `history`.
- **Pantallas**:
  - registro y login (exige el rol `user`);
  - vehículos disponibles por zona y tipo;
  - reserva activa con cuenta atrás (cancelar o empezar el viaje);
  - viaje en curso (cronómetro y fin eligiendo la zona de destino, con el coste);
  - historial (`/history/users/{sub}` y `/rides`);
  - perfil (editar y dar de baja);
  - incidencias (reportar y ver las mías).
- Solo muestra las acciones que permite la máquina de estados; un 409 del servicio se explica al usuario.

### 4.8 Locust (`tools/locust/`)

- `locustfile.py` con versiones fijadas en `requirements.txt` y un README.
- **Escenarios**:
  - flujo completo: alta y login en `on_start`, consulta de vehículos, reservar → empezar → terminar, reservar → cancelar;
  - contención: muchos usuarios a la vez sobre el mismo vehículo (exactamente un `201`; el resto `409`).
- Se ejecuta contra el entorno local y contra AWS. El informe va en `docs/informe-locust.md`: configuración, RPS, p50/p95/p99, errores, cuellos de botella (lecturas síncronas a `availability`, particiones calientes en DynamoDB, publicación del outbox) y justificación del escalado horizontal (réplicas de ECS sin estado, DynamoDB bajo demanda, colas por consumidor).

### 4.9 Documentación del bloque A

| Documento | Contenido |
|---|---|
| `docs/adr/ADR-001-base-de-datos-por-servicio.md` | Base de datos por servicio (la piden el enunciado y el plan; hoy no existe) |
| `docs/adr/ADR-007-reservas-sin-doble-reserva.md` | D2, D4 y D5 |
| `docs/adr/ADR-008-estructura-hexagonal-de-referencia.md` | Estructura `architecture` + `infrastructure` de `identity` y `profiles` como ejemplo de referencia para el refactor |
| `docs/architecture/identity.md` | Registro, login, formato del JWT y tokens de servicio |
| `docs/architecture/profiles.md` | Consumo de `UserRegistered`, preferencias y baja lógica |
| `docs/architecture/reservations-rides.md` | Vista de componentes y secuencias Mermaid de reserva, inicio, fin, expiración y compensación |
| `docs/architecture/incidents.md` | Flujo y relé a `maintenance` |
| `docs/architecture/reservation-expiration.md` | Lambda, regla de EventBridge, DLQ y reproceso |
| `docs/informe-locust.md` | Informe de carga |
| `apps/user-app/README.md` | Qué hace la app y cómo se arranca |
| Secciones en `services/README.md` y el README raíz | Las de cada servicio nuevo |

---

## 5. Cambios fuera del bloque A

Cada cambio se indica claramente en la revisión y lo aprueba su dueño antes del *merge* en `develop`.

| Fichero | Cambio | Aprueba |
|---|---|---|
| `docs/contracts/openapi/common.yaml` | Descripción definitiva de `bearerJwt` (D1) | Todos |
| `docs/contracts/openapi/README.md` | Ficheros y puertos de A; decisiones abiertas 1 y 2 cerradas | Todos |
| `docs/contracts/asyncapi/README.md` y `asyncapi.yaml` (`x-consumers`) | `reservations` como consumidor de `RideStarted` y `RideFinished`; prefijo `SYSTEM_COMPENSATION:` en `ReservationCancelled.reason`; decisión abierta 1 cerrada | C (y D para `SYSTEM_COMPENSATION:`) |
| `docs/architecture/vehicle-state-machine.md` | Decisión abierta 2 cerrada con un enlace al ADR-007 (y seguimiento a B en la revisión sobre `availability.yaml`, `maintenance.yaml` y lápida `CLOSED_RES#`) | B |
| `infra/local/localstack/init-aws.sh` | `create_consumer reservations "RideStarted RideFinished"`; despliegue de la Lambda, `put-function-event-invoke-config` con `on_failure` hacia DLQ y regla de EventBridge | D (y C) |
| `docker-compose.yml` | Los 5 servicios, `user-app` y el montaje del `.jar` de la Lambda | D |
| `.env.example` | `SEED_USERS_PASSWORD` (vacía, con comentario) | D |
| `services/pom.xml`, `lambdas/pom.xml` | Módulos nuevos | D |
| `.github/workflows/system-smoke.yml` | `/health` de los nuevos y flujo de usuario de principio a fin | D |
| `apps/maintenance-app` | Login con `identity` en lugar de pegar el JWT | B |
| `infra/terraform` | Tablas, servicios ECS, cola, Lambda y regla del bloque A con los módulos de D | D |

---

## 6. Riesgos y dependencias

| Riesgo | Respuesta |
|---|---|
| `infra/terraform` está vacío (bloque D) | Pedir el lunes los módulos genéricos de ECS, DynamoDB y Lambda. Si el jueves no están, A escribe sus recursos con la estructura que haya dejado D y cumpliendo AGENTS §8 |
| Aprobación de contratos | Los contratos se revisan con B, C y D y se aprueban antes del *merge* en `develop`. Hasta entonces se programa sobre la propuesta |
| `notifications` (D) no existe | La compensación (D5) publica `ReservationCancelled`, que `notifications` ya tiene en su filtro. Cuando exista, avisará al usuario; el flujo de A no depende de ello |
| Reglas programadas en LocalStack 4.14.0 | Comprobarlo el martes (ver 4.4) |

---

## 7. Calendario y seguimiento

Marca `[x]` con la fecha y el *merge* en `develop` cuando la tarea cumpla la definición de terminado.

**Domingo 6 · diseño y contratos**
- [x] A-00 · Plan del bloque A y [convenciones del proyecto](convenciones.md) (6 dic)
- [x] A-01 · Contratos OpenAPI: `identity.yaml`, `profiles.yaml`, `reservations.yaml`, `rides.yaml`, `incidents.yaml` (`contract-validator` en verde: 111/111, 96/96 ejemplos válidos) (6 dic)
- [x] A-02 · `common.yaml` (D1), README de OpenAPI (ficheros, puertos, decisiones cerradas), `vehicle-state-machine.md` y AsyncAPI (`reservations` consumidor de `RideStarted`/`RideFinished`, `@asyncapi/cli` en verde) (6 dic)
- [x] A-03 · ADR-001 y ADR-007 (6 dic)
- [x] A-04 · `docs/architecture/reservations-rides.md`: vista de componentes y secuencias (6 dic)
- [x] A-05 · Revisión de contratos con B, C y D y *merge* en `develop` (6 dic, merge `529b791`)

**Lunes 7 · usuarios**
- [x] A-06 · `identity` completo (requiere A-01) (7 dic, merge `92412b8` en `develop`; despliegue Terraform cubierto en A-17)
- [x] A-07 · `profiles` completo (requiere A-06 para la prueba de principio a fin) (7 dic, merge `92412b8` en `develop`; despliegue Terraform cubierto en A-17)
- [x] A-08 · `identity` y `profiles` en `docker-compose.yml` y `system-smoke.yml` (7 dic, merge `92412b8` en `develop`)

**Martes 8 · reservas**
- [x] A-09 · `reservations` completo, con consumidor de `RideStarted` y compensación (10 dic, merge `e4d08c9` en `develop`; despliegue Terraform cubierto en A-17)
- [x] A-10 · Lambda `reservation-expiration` con EventBridge y DLQ (local) y su documento (10 dic, merge `e4d08c9` en `develop`; despliegue Terraform cubierto en A-17)

**Miércoles 9 · viajes e incidencias**
- [x] A-11 · `rides` completo (31 dic, merge `c06344f` en `develop`; despliegue Terraform cubierto en A-17)
- [x] A-12 · `incidents` completo, con el relé a `maintenance` (31 dic, merge `54fae33` en `develop`; despliegue Terraform cubierto en A-17)

**Jueves 10 · interfaz e integración**
- [ ] A-13 · `user-app` completa (implementada el 31 dic; se marca al hacer el *merge* en `develop`; despliegue Terraform cubierto en A-17)
- [x] A-14 · Login real en `maintenance-app` (con B) (31 dic, merge `6f9388c` en `develop`)
- [ ] A-15 · Flujo de usuario de principio a fin en `system-smoke.yml` (el paso de `user-app` ya está escrito; falta verlo pasar en GitHub)

**Viernes 11 · carga, AWS y cierre**
- [ ] A-16 · Locust e `docs/informe-locust.md`
- [ ] A-17 · Terraform y despliegue en AWS Academy de las piezas de A; evidencias del flujo de usuario en AWS
- [ ] A-18 · Revisión final (`/code-review` de todo el bloque), README y documentación al día
