# Convenciones del proyecto y calidad del software

Este documento recoge **cómo se trabaja en UrbanMove**, tal y como está implementado en el código hasta el 6 de diciembre de 2026 (`zones`, `maintenance`, `availability`, `acquisitions`, `history`, las Lambdas `maintenance-detection` y `analytics-ingestion` y la `maintenance-app`).

- [`AGENTS.md`](../AGENTS.md) es la constitución: dice **qué** reglas hay. Este documento dice **cómo** se aplican aquí y dónde está el ejemplo a copiar. Si los dos chocan, manda `AGENTS.md` y hay que corregir este documento.
- Va dirigido a las personas del equipo y a cualquier agente de IA que trabaje en el repositorio. Antes de escribir código, léelo entero junto con `AGENTS.md`.

---

## 0. Principio rector: la calidad va primero

- **Sin atajos ni recortes.** No se deja nada para "si sobra tiempo", ningún `TODO` pendiente ni ningún test "para luego". Ante dos diseños, se elige el correcto aunque cueste más. Por ejemplo, una carrera entre servicios se resuelve o se compensa; no basta con documentarla.
- **Cada pieza se termina entera** según la [definición de terminado](#16-definición-de-terminado) antes de pasar a la siguiente.
- **Quien genera código con IA lo revisa y debe poder explicarlo** en la defensa. Nunca se pegan credenciales en un prompt.

---

## 1. Idioma y estilo

| Qué | Idioma | Ejemplo |
|---|---|---|
| Documentación, README, ADR, Javadoc y comentarios | **Español** | `/** Caso de uso: aplicar un evento del bus a la disponibilidad (consumidor idempotente). */` |
| Identificadores, nombres de tests, mensajes de log y de excepción, `detail` de los errores HTTP | **Inglés** | `log.info("Duplicate event ignored")`, `void repeatingAWithdrawPublishesTheEventOnlyOnce()` |
| Mensajes de commit | Inglés, Conventional Commits (ver §15) | `feat: add reservation state machine` |

Estilo Java (el de `zones` y `maintenance`):

- **Cada clase lleva un Javadoc de una línea** que dice su papel: `/** Adaptador DynamoDB del puerto de escritura: … */`.
- Las clases son **`final`** salvo que se diseñen para herencia. Las clases de utilidades tienen constructor privado.
- **`record`** para value objects, comandos, DTOs y configuración, validando en el constructor compacto y con copias defensivas (`List.copyOf`, `Set.copyOf`).
- **`sealed interface`** para jerarquías cerradas (estados, eventos de dominio) y `switch` con *pattern matching* exhaustivo, sin `default`.
- Todas las dependencias se comprueban en el constructor con **`Objects.requireNonNull`**.
- **Siempre llaves**, también en los `if` de una línea.
- **Nada de `null` en el dominio.** `Optional` para búsquedas y *Null Object* para ausencias con significado ([`ZoneRef`](../services/history/src/main/java/com/urbanmove/history/domain/ZoneRef.java)).
- **El tiempo y los identificadores se inyectan**: `Clock` y `Supplier<…Id>` / `Supplier<UUID>`. Así los tests son deterministas.
- Ningún identificador de dominio viaja como `String` suelto: se usan value objects (`VehicleId`, `ZoneId`, `UserId`…) con su patrón (`^veh-…`, `^usr-…`).

---

## 2. Estructura del repositorio y propiedad

La propiedad por bloques está en [`AGENTS.md` §2](../AGENTS.md) y en el [README](../README.md#reparto-por-bloques). Reglas prácticas:

- **No se toca el código de otro bloque** sin avisar a su dueño. Para un cambio fuera de tu bloque (`init-aws.sh`, `docker-compose.yml`, contratos, CI), se indica claramente en la revisión y se aprueba antes del *merge* en `develop`.
- **Puertos locales**: la tabla de [`docs/contracts/openapi/README.md`](contracts/openapi/README.md) es la fuente de verdad. Hoy están ocupados 8081–8089 y 8091–8095 (servicios), 8090 (`maintenance-app`), 8096 (`user-app`) y 4566 (LocalStack).

---

## 3. Pila tecnológica

| Parte | Tecnología | Dónde se fijan las versiones |
|---|---|---|
| Microservicios | Java 25, Javalin 7, Jackson, Nimbus JOSE (JWT), AWS SDK v2 (DynamoDB, SNS, SQS) con `url-connection-client`, SLF4J + Logback | [`services/pom.xml`](../services/pom.xml) |
| Lambdas | Java 25, `aws-lambda-java-core/events`, mismas librerías | [`lambdas/pom.xml`](../lambdas/pom.xml) |
| Herramientas | Java 25 (Maven); `map-viewer` y `dev-token` en JS y Python | [`tools/pom.xml`](../tools/pom.xml) |
| Apps | TypeScript sin framework, Vite, Vitest, jsdom, Node 26, nginx | `package.json` de cada app (versiones exactas, sin `^`) |
| Local | Docker Compose + **LocalStack 4.14.0** (las 2026.x piden cuenta) | [`docker-compose.yml`](../docker-compose.yml) |
| Tests | JUnit (Jupiter), Testcontainers, swagger-parser, networknt json-schema-validator | POM padre |

- **Sin framework de inyección** ([ADR-003](adr/ADR-003-pila-java-javalin.md)).
- **Una dependencia nueva solo entra si está justificada** y se declara con su versión en el POM padre, nunca en el del módulo.

---

## 4. Arquitectura de un microservicio

Plantilla: [`services/zones`](../services/zones). Modelo para publicar eventos: [`services/maintenance`](../services/maintenance). Modelo para consumir eventos: [`services/availability`](../services/availability) y [`services/history`](../services/history). Guía paso a paso: [`services/README.md`](../services/README.md#crear-un-servicio-nuevo-a-partir-de-la-plantilla).

```text
com.urbanmove.<servicio>/
├── <Servicio>Application.java   # Composición: el ÚNICO sitio donde se hace `new` de piezas de infraestructura
├── domain/                      # Agregados, value objects, estados (State), eventos de dominio, errores de dominio
│   └── event/                   # sealed interface DomainEvent + un record por evento
├── application/                 # Casos de uso (*UseCase.execute(command)), comandos, excepciones de aplicación
│   └── port/                    # Puertos segregados: *Reader, *Writer, IdempotencyStore, EventDispatcher, ProcessedEvents…
├── infrastructure/
│   ├── ServiceConfig.java       # record leído de variables de entorno
│   ├── aws/                     # AwsClients (timeouts), StartupWait
│   ├── dynamo/                  # <Servicio>Table (diseño de la tabla), Dynamo*Reader, Dynamo*Writer, *Items, *Cursor
│   ├── events/                  # EventEnvelopes, SnsOutboxPublisher, EventTranslator, SqsEventConsumer
│   ├── health/                  # DependencyHealthCheck + uno por dependencia
│   ├── http/ o <servicio>/      # Clientes de otros servicios (p. ej. HttpZoneCatalog)
│   ├── logging/JsonLogEncoder.java
│   └── seed/                    # Datos iniciales (flota, zonas)
└── interfaces/http/             # *HttpApi (rutas, middleware, errores), *Handlers, *Response, RequestParser,
                                 # ApiProblem, JwtVerifier, Role, HealthCheckHandler
```

Reglas que se cumplen en todos los servicios (y se comprueban en cada revisión):

1. **`domain/` solo importa `java.*`** y su propio paquete: nada de Javalin, Jackson, AWS ni SLF4J. Se puede comprobar con `grep '^import' …/domain`.
2. **El handler HTTP solo traduce.** Lee y valida la petición (`RequestParser`), llama a `useCase.execute(command)` y convierte el resultado en respuesta (`*Response.from`). No contiene reglas de negocio ni accede a la base de datos.
3. **Un caso de uso es una clase `final`** con dependencias por constructor y un único método público, `execute`.
4. **Puertos pequeños y separados por cliente (ISP).** Lectura y escritura van por separado (`MaintenanceOrderReader` / `MaintenanceOrderWriter`), y la idempotencia y la publicación tienen su propio puerto. Los servicios nuevos ponen los puertos en `application/port/`.
5. **Un adaptador por puerto.** Si un adaptador crece o implementa varios puertos, se divide como en el refactor de `maintenance` y `availability` (rama `dev/joel`): `DynamoOrderReader`, `DynamoOrderWriter`, `DynamoIdempotencyStore`, `OrderItems` (traducción entre ítem y snapshot) y `OrderCursor` (paginación); y en HTTP, `OrderActionHandlers` / `OrderQueryHandlers`. Si aun así un grupo queda grande, la alternativa es un handler por puerto de entrada (`CreateReservationHandler`…) y una clase `<Recurso>Routes` que solo registra rutas y roles, como en `reservations`: no envuelve lógica común, para que cada endpoint se lea entero en su fichero.
6. **`<Servicio>Application.start(ServiceConfig)`** crea los clientes, espera a DynamoDB (`StartupWait`), crea la tabla solo si `DYNAMODB_CREATE_TABLE=true`, conecta las piezas, arranca Javalin y devuelve un objeto `AutoCloseable`. Si algo falla durante el arranque, cierra los clientes ya creados.
7. **El código transversal se copia tal cual** (`ApiProblem`, `JwtVerifier`, `Role`, `HealthCheckHandler`, `JsonLogEncoder`, `AwsClients`, `StartupWait`): no hay librería compartida y está prohibido importar código de otro servicio (AGENTS 4.1). Lo único que se adapta es el nombre del paquete.

### 4.1 Tamaño y forma (Bloque A)

Las líneas son **solo de código**: no cuentan `package`, `import`, comentarios, Javadoc ni líneas en blanco.

| Ámbito | Aviso en revisión | Límite duro |
|---|---|---|
| Interfaz, sellada o no | > 35 | 50 |
| Clases y records de `architecture/` | > 70 | 120 |
| Métodos de `architecture/` (sin contar constructores que solo inyectan) | > 12 | 30 |
| Ficheros de `infrastructure/` | — | 200 (se extraen 1 o 2 colaboradores con sentido) |
| Métodos de `infrastructure/` | > 20 | 35 (única excepción: un `switch` plano de correspondencia uno a uno) |

Cumplir los límites no basta: una clase corta también puede hacer demasiado. En cada revisión se pregunta además:

1. ¿Se puede describir la clase en una frase sin usar "y"?
2. ¿Habla con más de un sistema externo (DynamoDB, SNS, otro servicio…)?
3. ¿Mezcla formato con lógica, o esquema con operaciones?
4. ¿Hay valores centinela (`-1`, `null`, cadena vacía) o ramas que nunca se ejecutan?
5. ¿Otro caso de uso repite los mismos pasos?

Son criterios para detectar responsabilidades mezcladas, no una excusa para crear envoltorios de menos de 15 líneas ni para romper las fronteras entre paquetes: a veces la respuesta correcta es dejarlo como está.

`<Servicio>Application.start` se lee como un índice: la composición se reparte en métodos privados con nombre (`createPersistence`, `createUseCases`, `startHttpServer`…).

**Jerarquías selladas:**

- Si **todos** los subtipos son datos sin cuerpo, van anidados en el fichero de la interfaz, sin `permits`.
- Si **alguno** tiene métodos, constantes o constructor compacto, **todos** van en ficheros hermanos, con `permits` explícito.
- Las subcarpetas por concepto se aplican en todos los niveles, también dentro de una carpeta ya creada (`usecases/ride/start/`).
- Cada familia repartida en ficheros tiene **su propia subcarpeta** (`model/relay/lifecycle/`, `model/access/caller/`, `in/http/answer/`…), para no llenar el directorio que la contiene. Java exige que la familia entera esté en un mismo paquete; si usa métodos visibles solo en el paquete, la clase que los define se mueve con ella (`IncidentReport`, `RetryPolicy`).
- Un subtipo que se importa desde fuera lleva un nombre que se entienda solo (`StartAction`, `HumanCaller`).
- Los records vacíos se escriben `record Nombre() implements X {}`, en una línea.

**Puertos y objetos:**

- Un `Reader` o `Writer` que supere 50 líneas por juntar 4 o más operaciones, cada una con su resultado sellado, se divide por capacidad.
- No se declaran clases internas (`class`) ni `record` anidados con métodos, campos estáticos o validaciones en su constructor: cada tipo con comportamiento va en su propio fichero. Los `record` anidados quedan reservados a datos puros (`{}` en una línea o, en DTOs de puerto, copia defensiva de colecciones).
- No se crean ficheros de menos de 15 líneas en `infrastructure/` cuyo único fin sea reenviar una llamada o envolver un primitivo.
- Un record o evento de dominio con más de 7 campos agrupa los que van juntos en un value object. Varios adaptadores HTTP no repiten los mismos argumentos: reciben un record de configuración.
- Los casos de uso se construyen con su constructor, sin *builders*. Los *builders* quedan para los tests y para filtros con muchos campos opcionales.

**Tests:** las cinco carpetas `architecture/`, `contract/`, `infrastructure/`, `integration/` y `unit/`, con *suites* cohesivas (orientativamente 20–30 ficheros), sin borrar casos límite, de concurrencia ni de contrato.

Los límites duros y la forma de las jerarquías selladas los comprueba `StyleRulesTest`. Cada servicio lo incorpora cuando se limpia; hoy lo tienen `incidents`, `rides`, `reservations` e `identity`.

---

## 5. Patrones de diseño, tal y como están implementados

| Patrón | Implementación de referencia | Cómo se hace aquí |
|---|---|---|
| **State** | [`MaintenanceOrderState`](../services/maintenance/src/main/java/com/urbanmove/maintenance/domain/MaintenanceOrderState.java), [`VehicleState`](../services/availability/src/main/java/com/urbanmove/availability/domain/VehicleState.java) | `sealed interface` de visibilidad de paquete con un método por acción. Por defecto cada método lanza `InvalidStateTransitionError(from, action)`. Hay una clase `final` *singleton* por estado, que solo sobrescribe las acciones legales, y una fábrica `of(status)`. El agregado guarda el estado y delega en él |
| **Agregado persistible** | [`MaintenanceOrder`](../services/maintenance/src/main/java/com/urbanmove/maintenance/domain/MaintenanceOrder.java) | Un `record Snapshot` interno con `open(...)` (creación), `rehydrate(snapshot)` (carga) y `snapshot()` (guardado). Lleva un `version` para el bloqueo optimista y comprueba sus invariantes en el constructor |
| **Observer (eventos de dominio)** | `MaintenanceOrder.pullDomainEvents()` + [`PerformOrderActionUseCase`](../services/maintenance/src/main/java/com/urbanmove/maintenance/application/PerformOrderActionUseCase.java) | El agregado acumula eventos y el caso de uso los recoge, los envuelve en `OutgoingEvent(eventId, correlationId, event)` y los pasa al *writer*. Tras el commit se llama a `EventDispatcher.dispatch` |
| **Outbox** | [`SnsOutboxPublisher`](../services/maintenance/src/main/java/com/urbanmove/maintenance/infrastructure/events/SnsOutboxPublisher.java), [ADR-005](adr/ADR-005-dynamodb-y-outbox.md) | `OUTBOX#eventId` se escribe **en la misma transacción** que el cambio. Se publica en SNS justo después y se borra. Un proceso cada 5 s (`relayPending`) reintenta los que quedaron pendientes |
| **Strategy** | [`DetectionRule`](../lambdas/maintenance-detection/src/main/java/com/urbanmove/maintenancedetection/domain/DetectionRule.java) + `DetectionRules` | Una interfaz por algoritmo y una colección que las recorre. Una regla nueva se añade como implementación nueva, sin tocar el orquestador (OCP) |
| **Consumidor idempotente** | [`ApplyVehicleEventUseCase`](../services/availability/src/main/java/com/urbanmove/availability/application/ApplyVehicleEventUseCase.java) | `PROCESSED#eventId` con `attribute_not_exists` **en la misma transacción** que el efecto. El resultado es `APPLIED`, `DUPLICATE` (log INFO `"Duplicate event ignored"`) o `REJECTED` (transición ilegal: WARN, se marca como procesado y se hace ACK) |
| **Capa anticorrupción** | `EventTranslator` de availability y history | Convierte el JSON del bus en los hechos que interesan al servicio. Un evento que el servicio no consume se ignora con ACK; un JSON roto **no** recibe ACK y acaba en la DLQ |
| **`Idempotency-Key`** | `IdempotencyStore` + `IDEMPOTENCY#key` | Se guardan la operación y el recurso afectado, con TTL de 24 h. Repetir la petición devuelve la misma respuesta sin repetir el efecto. Usar la clave con otra operación devuelve `409 /problems/idempotency-key-reused`. Si dos peticiones idénticas llegan a la vez, la segunda pierde la condición de la transacción y se resuelve como repetición |
| **Candado de unicidad** | `VEHICLE#<id>#ACTIVE` en maintenance, `ROUTE#…#ACTIVE` en relocation | Un ítem con `attribute_not_exists` dentro de la transacción. Se borra cuando el recurso deja de estar activo |
| **Bloqueo optimista** | `version` / `rowVersion` | `ConditionExpression` sobre la versión leída; si falla, `409 /problems/concurrent-update` |
| **Null Object** | [`ZoneRef`](../services/history/src/main/java/com/urbanmove/history/domain/ZoneRef.java) | Representa la ausencia sin `null` |
| **Singleton (solo infraestructura)** | `*Application.start`, holder `Shared.INSTANCE` en las Lambdas | Los clientes de AWS y HTTP se crean una vez y se inyectan. **Nunca** se guarda estado de negocio en memoria (AGENTS 5.1) |

---

## 6. API REST y contratos

- **El contrato va primero.** El `.yaml` existe en [`docs/contracts/openapi/`](contracts/openapi/README.md) antes que el código, y `contract-validator` lo comprueba solo. Sus reglas: `GET /health` sin autenticación; `bearerJwt` en todo lo demás, con los roles en la `description`; `X-Correlation-Id`; errores RFC 7807 con `correlationId`; `Idempotency-Key` obligatoria en todo `POST` salvo los declarados con `x-naturally-idempotent` y su motivo; tipos compartidos referenciados desde `asyncapi/schemas/common.schema.json`.
- **Acciones como `POST /recurso/{id}/accion`**, cada una ligada a una transición de la máquina de estados. Nunca se escribe un estado arbitrario.
- **Tipos de error en uso** (no se inventan otros si alguno de estos sirve):

  | `type` | Estado | Cuándo |
  |---|---|---|
  | `/problems/validation` | 400 | Petición inválida. **Todos** los errores juntos en `errors[]` (`field`, `message`); los campos desconocidos se rechazan |
  | `/problems/unauthorized` | 401 | Falta el JWT o no es válido |
  | `/problems/invalid-credentials` | 401 | Email desconocido, contraseña errónea o cuenta `DELETED` en `POST /auth/login` (anti-enumeración) |
  | `/problems/forbidden` | 403 | El rol no está permitido o el recurso es de otro usuario |
  | `/problems/not-found` | 404 | El recurso no existe |
  | `/problems/invalid-state-transition` | 409 | Transición ilegal (con `currentState` y `action`) |
  | `/problems/concurrent-update` | 409 | Ha fallado el bloqueo optimista |
  | `/problems/idempotency-key-reused` | 409 | La clave ya se usó para otra operación |
  | `/problems/email-already-registered` | 409 | Correo ya registrado en otra cuenta activa (`identity`) |
  | `/problems/last-admin` | 409 | Intento de retirar el rol `admin` o dar de baja al último administrador humano activo (`identity`) |
  | `/problems/active-order-exists` | 409 | Choque con un candado de unicidad (en maintenance) |
  | `/problems/dependency-unavailable` | 503 | Otro servicio no respondió tras los reintentos |
  | `/problems/internal` | 500 | Error inesperado; nunca se exponen detalles internos |

  *(Las respuestas estándar de protocolo HTTP generadas por Javalin —como `405 Method Not Allowed` con `prefer405over404 = true`— se mapean de forma uniforme a `/problems/<estado-http>`, p. ej. `/problems/method-not-allowed`, en todos los servicios.)*

- **Autorización**: cada ruta declara sus roles al registrarse (`config.routes.get(path, handler, roles…)`). La pertenencia (un `user` solo ve lo suyo) se comprueba con el `sub` del JWT y devuelve `403`, como en `GET /history/users/{userId}`.
- **Paginación**: `limit` (1–200, 50 por defecto) y un `cursor` opaco; la respuesta incluye `nextCursor`.
- **Formato del JWT**: HS256 con `JWT_SECRET`, claims `sub` (`usr-…` o `svc-…`), `roles` (`user`, `maintenance`, `admin`), `iat` y `exp`. Lo emite `identity`; los tokens de servicio los firma cada Lambda con [`ServiceTokenIssuer`](../lambdas/maintenance-detection/src/main/java/com/urbanmove/maintenancedetection/infrastructure/http/ServiceTokenIssuer.java). No se cambia sin que lo aprueben todos los bloques.

---

## 7. Eventos de dominio

- **El envelope es obligatorio y cerrado**: `eventId`, `timestamp` (`yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`, UTC), `source` (`urbanmove.<productor>`, **fijado por evento**), `eventType`, `schemaVersion` (`"1.0.0"`), `correlationId` y `payload`. Se construye en `infrastructure/events/EventEnvelopes.java`.
- **Payloads estrictos** (`additionalProperties: false`). Los identificadores llevan prefijo (`veh-`, `usr-`, `res-`, `ride-`, `mnt-`, `rel-`), el dinero se escribe `{"amount": 4.88, "currency": "EUR"}` y las zonas como *slug*.
- **Bus**: un único tópico, `urbanmove-domain-events`, con una cola SQS por consumidor (`<consumidor>-queue` + `<consumidor>-dlq`, `maxReceiveCount = 3`), filtro por el atributo de mensaje `eventType` y `RawMessageDelivery`. En local lo crea [`infra/local/localstack/init-aws.sh`](../infra/local/localstack/init-aws.sh) con `create_consumer`.
- **Consumidor nuevo**: una línea `create_consumer` en `init-aws.sh`, una fila en la tabla del catálogo de [`asyncapi/README.md`](contracts/asyncapi/README.md) y la aprobación de C.
- **Cambiar un esquema**: el proceso está en el README de AsyncAPI (revisión con esquema y ejemplo, subida de `schemaVersion` y aprobación del productor y de todos los consumidores antes del *merge* en `develop`).

---

## 8. Persistencia (DynamoDB)

- **Una tabla por servicio** (`urbanmove-<servicio>`), `PAY_PER_REQUEST` ([ADR-005](adr/ADR-005-dynamodb-y-outbox.md)). Nunca se comparte ni se consulta la tabla de otro servicio ([ADR-001](adr/ADR-001-base-de-datos-por-servicio.md); AGENTS 1.1.2).
- **Tabla única con prefijos** en `pk` (`ORDER#`, `IDEMPOTENCY#`, `OUTBOX#`, `PROCESSED#`, candados `…#ACTIVE`) y un índice disperso `gsi1` (`gsi1pk`, `gsi1sk`) para listados por estado y para el outbox. El TTL va en `expiresAt`.
- **El diseño de la tabla está en una clase**: `<Servicio>Table` con las constantes, las funciones de clave (`orderKey(id)`, `outboxKey(id)`…) y `createIfMissing`. En `identity`, `createIfMissing` está aparte, en `IdentityTableSetup`, para que `IdentityTable` contenga solo el esquema.
- **Escrituras de negocio con `TransactWriteItems`** y condiciones. El índice del elemento que falla en `TransactionCanceledException` se traduce a una excepción de aplicación concreta.
- **Lecturas por id consistentes** (`consistentRead(true)`); las del GSI son eventuales, y eso se documenta.
- En AWS las tablas las crea Terraform; en local, el propio servicio con `DYNAMODB_CREATE_TABLE=true`.

---

## 9. Configuración y secretos

- **`ServiceConfig`** es un `record` con `fromEnvironment(Map<String, String>)`, valores por defecto para local y `required(...)` para los secretos. Su `toString()` **nunca** muestra secretos.
- Nombres de variables usados en todos los servicios: `PORT`, `AWS_REGION`, `AWS_ENDPOINT_URL`, `DYNAMODB_TABLE`, `DYNAMODB_CREATE_TABLE`, `EVENTS_TOPIC_ARN`, `EVENTS_QUEUE_URL`, `JWT_SECRET`, `<SERVICIO>_URL`, `*_SEED_FILE`.
- **Secretos**: solo en `.env` (está en `.gitignore`, plantilla en `.env.example`) y en GitHub Secrets. Ninguna clave, contraseña o token en el código, los Dockerfile, Terraform ni los logs. Los tests usan una constante de prueba evidente (`test-only-secret-…`).
- Las credenciales `test/test` de LocalStack en `docker-compose.yml` no son secretos; en ECS se usa `LabRole`.

---

## 10. Observabilidad y resiliencia

- **Logs JSON** con `JsonLogEncoder` y `logback.xml` (`<service>` = `<servicio>-service`), con el formato de AGENTS 6.2. Se escriben con pares clave-valor: `log.atInfo().addKeyValue("reservationId", id).log("Vehicle reserved")`.
- **`correlationId` en el MDC**. En HTTP se asigna en un `before` (se toma la cabecera si es un UUID válido o se genera uno), se devuelve en la respuesta y se borra en un `after`. En SQS se extrae del envelope antes de procesar el mensaje. Se propaga en las llamadas HTTP salientes y en todos los eventos publicados.
- **Niveles**: INFO para hechos de negocio y duplicados ignorados; WARN para errores recuperables, eventos rechazados y reintentos; ERROR para lo inesperado. Nunca se registran tokens, contraseñas ni datos personales.
- **`GET /health`**: lista de `DependencyHealthCheck` (DynamoDB, SNS, SQS, otros servicios); responde `200 UP` o `503 DOWN` con el detalle de cada dependencia.
- **Timeouts siempre**: AWS SDK con 2 s por intento y 3 s por llamada (`AwsClients`); HTTP a otros servicios con 3 s.
- **Reintentos** con espera exponencial y *jitter* completo, **solo en fallos transitorios** (error de red, 429, 5xx): `RetryPolicy` en las Lambdas y `HttpZoneCatalog` en acquisitions. Tras agotarlos se devuelve `503 /problems/dependency-unavailable`, indicando que se repita con la misma `Idempotency-Key`.
- **Degradación elegante**: si fallan `notifications`, `history` o `analytics`, nunca se bloquea reservar, empezar ni terminar un viaje (AGENTS 6.4). Esos servicios se comunican por eventos.

---

## 11. Tests

Organización en `src/test/java/com/urbanmove/<servicio>/`:

| Carpeta | Qué prueba | Cómo |
|---|---|---|
| `domain/` | Agregados y máquinas de estados (mismo paquete, para acceder a lo que es de paquete) | **Matriz completa estado × acción** con `@ParameterizedTest(name = "{0} --{1}--> {2}")`: las legales llegan al estado esperado y las ilegales lanzan `InvalidStateTransitionError` sin cambiar nada |
| `unit/` | Casos de uso | Fakes en memoria (`InMemory*Store`, `synchronized`) que **lanzan las mismas excepciones** que el adaptador real (Liskov). Sin red ni Docker |
| `contract/` | Respuestas HTTP reales contra el `.yaml` y eventos contra AsyncAPI | Helper `Contracts` (swagger-parser + networknt), incluidos los eventos que llegan de verdad a una cola SQS |
| `integration/` | El servicio completo | Testcontainers con `localstack/localstack:4.14.0` (`SERVICES=dynamodb,sns,sqs`), el servicio arrancado con `Application.start` y llamadas HTTP con JWT firmado con el secreto de test. Base común `*TestSupport` |
| `infrastructure/` | Piezas técnicas aisladas | P. ej. `StartupWaitTest`, `RetryPolicyTest` |

Casos obligatorios en todo servicio que escribe:

- `Idempotency-Key` repetida → misma respuesta, efecto una sola vez; clave reutilizada para otra operación → 409.
- **Concurrencia real**: N peticiones simultáneas sobre el mismo recurso → exactamente una gana (`simultaneousIdenticalRequestsCreateOneOrder`, `underConcurrencyOnlyOneOrderIsCreated`).
- Errores de validación: todos juntos; 401 sin token; 403 con un rol no permitido o con un recurso ajeno.
- Si publica eventos: el flujo completo publica cada evento una sola vez con el `correlationId` de la petición, y un evento que no se pudo publicar sale más tarde (`anEventThatCouldNotBePublishedIsRelayedLater`).
- Si consume eventos: un duplicado se ignora; un evento no consumido recibe ACK; un JSON roto no.

Nombres de los tests: **frases en inglés** que describen el comportamiento (`aVehicleCannotGoBackToTheStreetWithoutBeingMarkedReady`). Se agrupan con `@Nested` y se usa `@DisplayName` en español para las matrices.

```bash
cd services && mvn test                 # todos (integración necesita Docker)
cd services && mvn -pl <servicio> test  # uno
cd lambdas && mvn test
cd tools && mvn -pl contract-validator test
cd apps/<app> && npm test && npm run typecheck && npm run build
```

---

## 12. Docker y entorno local

- **Dockerfile en dos etapas** (como [`zones/Dockerfile`](../services/zones/Dockerfile)):
  - Contexto `services/`. Primero se copian solo los `pom.xml` y se ejecuta `dependency:go-offline`, para que Docker reutilice esa capa; luego `package -DskipTests`.
  - La imagen final es `eclipse-temurin:25-jre-alpine`, con usuario sin privilegios, `HEALTHCHECK` con `wget /health` y `-XX:MaxRAMPercentage=75`.
- **docker-compose**: cada servicio repite el mismo bloque (`AWS_*`, `DYNAMODB_TABLE`, `DYNAMODB_CREATE_TABLE: "true"`, `JWT_SECRET: ${JWT_SECRET:?…}`, `depends_on: localstack: service_healthy` y `restart: unless-stopped`) con un comentario por variable no evidente.
- **Lambdas en local**: las compila el servicio `lambda-build` y las despliega `init-aws.sh` (función `deploy_<lambda>`, `--role …/LabRole`, `memory 256`, `timeout 30`). Las conectadas a SQS usan `ReportBatchItemFailures`. Si el `.jar` no existe, se avisa y el bus sigue funcionando.
- Los `*.sh` y `Dockerfile` usan finales de línea LF (`.gitattributes`).

---

## 13. Lambdas

Referencia: [`lambdas/maintenance-detection`](../lambdas/maintenance-detection) y su [documento](architecture/maintenance-detection.md).

- Misma arquitectura hexagonal. El *handler* vive en `interfaces/` y solo traduce el evento de entrada, delega y construye la respuesta.
- **Composición una vez por contenedor**: un `record LambdaComponents` creado desde `LambdaConfig.fromEnvironment` y guardado en un *holder* estático (`Shared.INSTANCE`), que actúa como *lazy singleton* (AGENTS 5.1). Además, un constructor de paquete que recibe los componentes, para los tests.
- Antes de cada mensaje se comprueba el tiempo restante (`safetyMargin`): si no hay margen, el mensaje vuelve a la cola.
- Si escribe en otro servicio, lo hace **por su API REST** con token de servicio (`ServiceTokenIssuer`, `sub = svc-<lambda>`), timeout y `RetryPolicy`. Nunca toca la base de datos de otro servicio.
- Toda Lambda asíncrona tiene DLQ y un procedimiento documentado para reprocesarla.

---

## 14. Apps cliente (TypeScript)

Referencias: [`apps/maintenance-app`](../apps/maintenance-app/README.md) para una app pequeña y [`apps/user-app`](../apps/user-app/README.md) para una con varias áreas.

- Carpetas hexagonales: `domain/` (modelos, máquinas de estados, sesión), `application/` (flujos de trabajo y `ports.ts`), `infrastructure/` (`httpClient.ts`, `httpApis.ts`, `sessionStore.ts`, `ids.ts`) e `interfaces/ui/` (vistas). `main.ts` conecta todo por constructor.
- **Cuando la app crece**, dos cambios sobre esa base, como en `user-app`:
  - `composition/` conecta las piezas en lugar de `main.ts`: un núcleo común (`core.ts`) y una función por *feature*, que recibe el núcleo y devuelve sus pantallas. Añadir una pantalla no toca el arranque.
  - Los puertos se reparten en `application/ports/`, un fichero por grupo de servicios, para que cada flujo dependa solo de lo que usa.
- Un test comprueba qué puede importar cada carpeta (`test/architectureBoundaries.test.ts`).
- **Cada pantalla tiene su `AbortSignal`**, que se aborta al salir y se pasa a todas sus peticiones y esperas.
- **TypeScript estricto** (`strict`, `noUnusedLocals`, `noImplicitReturns`…) y sin framework.
- **`HttpClient`**: JWT, `X-Correlation-Id` nuevo en cada petición, timeout de 3 s y 3 intentos con *backoff* y *jitter*, solo en fallos transitorios. Los errores RFC 7807 se leen enteros y se muestra el `correlationId`.
- **`Idempotency-Key` en cada POST**, salvo los que el contrato declara `x-naturally-idempotent` (como el login), y reutilizada si el usuario repite la misma acción tras un fallo (`idempotentActions.ts`).
- **Sin XSS**: el DOM se construye con el helper `h()` y `textContent`, nunca con `innerHTML`. nginx envía una CSP estricta y cabeceras de seguridad.
- **Sin CORS**: nginx (o Vite en desarrollo) reenvía `/api/<servicio>/` a cada microservicio. El token se guarda en `sessionStorage`.
- La app solo muestra las acciones que la máquina de estados permite, pero quien decide es el servicio: un 409 se muestra al usuario.
- Tests con Vitest por capa: `test/domain`, `test/application`, `test/infrastructure` y `test/interfaces` (jsdom).
- **Tests de contrato** (`npm run test:contract`): comprueban contra `docs/contracts/openapi` lo que la app envía y las respuestas de ejemplo que usan sus tests. Van en un comando aparte, porque la imagen Docker no ve `docs/`.

---

## 15. Git, revisión y CI

- **Ramas**: `main` es la entrega; `develop` es la integración y debe funcionar siempre. Se trabaja en una rama por tarea o en la personal `dev/<nombre>`, pasa por una **revisión** y se cierra integrando los cambios con un *merge* en `develop`.
- **Commits**: Conventional Commits en inglés, en minúscula y en imperativo (`feat:`, `fix:`, `docs:`, `test:`, `refactor:`, `chore:`), un cambio lógico por commit. `[skip ci]` solo en *merges* sin cambios de código.
- **Los cambios en `docs/contracts/`** los aprueban todos los bloques afectados antes de fusionarse.
- **CI** (`.github/workflows/`):

  | Workflow | Qué hace |
  |---|---|
  | `services.yml` | Detecta los módulos de `services/pom.xml` afectados (todos si cambian el POM padre, el workflow o los contratos) y ejecuta sus tests |
  | `lambdas.yml` | Lo mismo con las Lambdas: tests y `package` |
  | `apps.yml` | Cada app con `package.json`: `npm ci`, `typecheck`, `test`, `test:contract` si lo tiene y `build`. Si hay `Dockerfile`, construye la imagen y valida su nginx. Un cambio en los contratos ejecuta las apps con tests de contrato |
  | `contracts.yml` | `contract-validator` sobre todos los contratos OpenAPI y AsyncAPI |
  | `tools.yml` | Herramientas Java y `map-viewer` |
  | `system-smoke.yml` | Arranca `docker compose` completo con un `JWT_SECRET` efímero, comprueba los `/health`, una llamada autenticada a través de nginx, los flujos de `infra/local/smoke/`, el bucket del Data Lake y las Lambdas |

  Un servicio nuevo entra en la CI al añadirlo a `<modules>` del POM padre. Hay que añadir también su `/health` a `system-smoke.yml`.

---

## 16. Definición de terminado

Una pieza (servicio, Lambda, app o herramienta) está terminada cuando cumple **todo** esto:

- [ ] El contrato OpenAPI y AsyncAPI está escrito, aprobado y validado por `contract-validator`.
- [ ] La arquitectura hexagonal se respeta (§4) y se aplican los patrones exigidos (§5): State, Strategy, Observer/outbox, consumidor idempotente, `Idempotency-Key`.
- [ ] Tests de dominio (matriz completa), de casos de uso, de integración (incluida la concurrencia) y de contrato, todos en verde.
- [ ] `GET /health` con sus dependencias, logs JSON con `correlationId`, timeouts y reintentos.
- [ ] Integrada en `docker-compose.yml`, en `init-aws.sh` si consume o publica y en `system-smoke.yml`.
- [ ] Desplegable con Terraform en AWS Academy (`LabRole`, sin NAT, tamaño mínimo y `force_destroy`).
- [ ] Documentación al día:
  - `docs/architecture/<pieza>.md` con secuencias Mermaid.
  - Sección en `services/README.md`.
  - Tablas de los README de contratos.
  - ADR si hubo una decisión.
- [ ] CI en verde, revisión aprobada y *merge* en `develop`.

---

## 17. Documentación y ADR

- **La documentación se escribe con el código**, no al final. Un servicio o Lambda tiene su `docs/architecture/<nombre>.md` (ver [`history.md`](architecture/history.md) o [`maintenance-detection.md`](architecture/maintenance-detection.md)): qué hace, diagrama de secuencia Mermaid, tabla de qué pasa con cada mensaje o error y cómo se reprocesa la DLQ.
- **Formato de los ADR**: fichero `docs/adr/ADR-NNN-titulo-corto.md` y título `# ADR-NNN · Título`. Secciones **Contexto**, **Decisión**, **Consecuencias** (a favor / en contra) y **Alternativas descartadas**. Numeración consecutiva; un ADR pendiente de aprobación lo indica.
- **Decisiones abiertas**: las listas de "Decisiones abiertas" de los README se cierran de forma explícita (texto tachado + "**Resuelta en …**"). No se borran.
