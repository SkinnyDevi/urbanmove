# ADR-008 · Estructura hexagonal de referencia (`identity`, `profiles`, `reservations`, `rides`, `incidents` y `reservation-expiration`)

- **Estado:** **propuesto**. Se aplica ya a `identity`, `profiles`, `reservations`, `rides`, `incidents` y la Lambda `reservation-expiration`. Las desviaciones de [`AGENTS.md`](../../AGENTS.md) y de [`convenciones.md`](../convenciones.md) son **conscientes** y se recogen en [Desviaciones](#desviaciones-respecto-a-agentsmd-y-convencionesmd). Hay un punto pendiente de confirmar con el profesor (D4).
- **Ámbito:** `services/identity`, `services/profiles`, `services/reservations`, `services/rides`, `services/incidents` y `lambdas/reservation-expiration` (bloque A). Son el **ejemplo de referencia** hacia el que se refactorizará después el resto de servicios y Lambdas.
- **Relacionados:** [`AGENTS.md`](../../AGENTS.md) §4 y §5.3, [`convenciones.md`](../convenciones.md) §1, §4 y §5, [ADR-003](ADR-003-pila-java-javalin.md) (sin framework de inyección) y [ADR-005](ADR-005-dynamodb-y-outbox.md) (bloqueo optimista).

## Contexto

La primera versión de `identity` y `profiles` reveló varios problemas que también existen, en mayor o menor medida, en el resto del repositorio:

- **Comprobaciones defensivas repetidas.** Hay unas 8 llamadas a `Objects.requireNonNull` por cada 100 líneas, frente a 2–2,5 en `zones` y `maintenance`. El mismo valor se comprueba en el método de fábrica, otra vez en el constructor y otra vez en el `Result` que lo envuelve.
- **Estados ilegales representables.** Los agregados son `record` con `Optional<EmailAddress>`, `Optional<PasswordHash>` y `Optional<Instant> deletedAt`, más un `Status`. El constructor necesita un `switch` para impedir combinaciones imposibles, como una cuenta `DELETED` con email. `Profile` comprueba 7 condiciones.
- **Dos caminos de validación por value object.** El constructor lanza una excepción y `parse(raw, field)` devuelve un `ValidationResult`, y las reglas no siempre coinciden (`FullName`). Además `field` (`"roles[0]"`) mete rutas del JSON de HTTP en el núcleo.
- **Puertos que no usa ningún caso de uso.** `TokenVerifier` está en `ports/out`, pero solo lo necesita el middleware HTTP. El health check (`CheckHealth`, `DependencyHealthCheck`) es operativo y no de negocio.
- **Estructura poco legible.** Hay carpetas planas de 9 a 13 ficheros y un paquete `architecture/domain` mezclado con `port/in`, `port/out` y `usecase`. La plantilla (`zones`) y `maintenance` tampoco coinciden: en uno los puertos están en `domain/` y en el otro en `application/port/`.

El equipo trabaja con el estilo hexagonal del profesor de la asignatura: `architecture` (el hexágono) y `infrastructure` (lo intercambiable). Este ADR fija ese estilo y lo aplica con criterio para que sirva de modelo.

## Decisión

### D1 · Dos zonas: `architecture` e `infrastructure`

```text
com.urbanmove.<servicio>/
├── architecture/            # El hexágono: puro, sin dependencias externas ni implementaciones concretas
│   ├── model/               # Agregados, value objects, eventos de dominio, quién llama (Caller)
│   ├── ports/
│   │   ├── in/              # Lo que el servicio ofrece: una interfaz por caso de uso, con su Command y su Result
│   │   └── out/             # Lo que el servicio necesita: persistencia, seguridad, eventos…
│   └── usecases/            # Implementación de ports/in, orquestando model + ports/out
└── infrastructure/          # Lo intercambiable: adaptadores y composición
    ├── in/                  # Adaptadores que llaman a ports/in (http, events)
    ├── out/                 # Adaptadores que implementan ports/out (mismos nombres de carpeta)
    ├── health/              # Health check operativo (D8)
    ├── aws/                 # Soporte técnico AWS (AwsClients, StartupWait)
    ├── logging/             # Soporte técnico de logs JSON (JsonLogEncoder)
    ├── security/            # Soporte técnico de seguridad compartido (p. ej. JwtSecretPolicy)
    ├── http/                # Soporte técnico HTTP compartido entre in y out (p. ej. RequestContextHolder en profiles)
    └── config/              # <Servicio>Application, ServiceConfig: el único sitio con `new` de infraestructura
```

Reglas de dependencia:

1. `architecture/**` solo importa `java.*` y su propio código. Nada de Javalin, Jackson, AWS SDK, Nimbus ni SLF4J.
2. `model` no conoce `ports` ni `usecases`.
3. `ports/in` no importa `ports/out` (los adaptadores de entrada no quedan acoplados a los tipos de salida).
4. `usecases` depende de `model`, `ports/in` (los implementa) y `ports/out` (los usa).
5. `infrastructure` puede depender de `architecture`. Nunca al revés.
6. `infrastructure/in` no importa `infrastructure/out`, `infrastructure/health` ni `infrastructure/config`; `infrastructure/out` no importa `infrastructure/in`, `infrastructure/health` ni `infrastructure/config`; **ningún paquete fuera de `infrastructure/config` (incluidos los paquetes técnicos `aws/`, `logging/`, `security/`, `http/` y `health/`) importa `infrastructure/config`** (grafo estrictamente acíclico: solo `infrastructure/config` cablea todo). Las utilidades técnicas compartidas por `in`, `out` o `config` viven directamente bajo `infrastructure/<técnico>/` (fuera de `in/` y `out/`) para mantener tanto el aislamiento `in ↛ out` como el espejo 1-a-1 `ports/out ↔ infrastructure/out`.
   - *Excepción explícita del patrón outbox ([ADR-005](ADR-005-dynamodb-y-outbox.md)):* la clase que arma la transacción (`out/persistence/transaction/TransactionItems` en `identity` y `reservations`, y `out/persistence/DynamoRideWriter` en `rides`) recibe `out/events/EventEnvelopes` por constructor para serializar el ítem `OUTBOX#` dentro de la misma `TransactWriteItems`, y la clase que lee y borra los ítems `OUTBOX#` (`out/events/OutboxStore` en `identity`, `out/events/SnsOutboxPublisher` en `reservations` y `rides`) usa las constantes de partición/claves de `out/persistence/<Servicio>Table` (`IdentityTable`, `ReservationsTable`, `RidesTable`); no sienta precedente para acoplar adaptadores de `out/` entre sí.
   - *Punto de entrada de AWS Lambda (`reservation-expiration`):* sin ninguna excepción a la regla 6. El punto de entrada mínimo (`ReservationExpirationHandler`, `RequestHandler<ScheduledEvent, Map<String, Object>>`) vive en `infrastructure/config/` —análogo a `<Servicio>Application`—, mantiene el *lazy singleton* `Shared.INSTANCE` (`AGENTS.md` §5.1) y delega inmediatamente en el adaptador primario puro `infrastructure/in/lambda/ExpirationEventAdapter`, que no importa `infrastructure/config/`.

### D2 · Subcarpetas por concepto, no por número de ficheros

Una subcarpeta está justificada cuando:

1. **Nombra una capacidad o un concepto real** del servicio que alguien buscaría. No se agrupa por tipo técnico (`enums/`, `records/`, `result/`, `exceptions/`).
2. **Sus carpetas hermanas están al mismo nivel conceptual**, de forma que leer los nombres de las carpetas explique el servicio.
3. **Se refleja en el otro lado:** `ports/in/X` ↔ `usecases/X`, y `ports/out/X` ↔ `infrastructure/out/X`, con nombres idénticos.

Las mismas reglas se aplican dentro de una carpeta ya creada: si reúne varios conceptos, se vuelve a dividir (`model/ride/lifecycle/`, `usecases/ride/start/`, `out/persistence/listing/`). Una carpeta con un solo fichero es válida si cumple lo anterior. No son válidas una carpeta intermedia que solo contiene otra carpeta ni las carpetas inventadas para cuadrar un número. Los tipos genéricos (`ParseResult`, `TransitionResult`) pueden quedarse en la raíz de `model`, salvo que sus subtipos vayan en ficheros propios (D3): entonces la familia tiene su subcarpeta (`model/parse/`).

**`identity`:**

```text
architecture/
├── model/
│   ├── account/          UserId, FullName, UserFilter, PageRequest, UserPage
│   │   └── lifecycle/    UserAccount (ActiveAccount | DeletedAccount), AccountChange, DomainEvent (UserRegistered)
│   ├── credential/       EmailAddress, RawPassword, NewPassword, PasswordHash
│   ├── access/           Role, RoleSet, RoleListParser, ParseRolesResult, Caller (Human | Service), ServiceId
│   ├── IdFormat.java
│   ├── ParseResult.java
│   └── TransitionResult.java
├── ports/
│   ├── in/
│   │   ├── account/          RegisterUser, GetCurrentUser, DeleteCurrentUser
│   │   ├── authentication/   AuthenticateUser, AccessToken
│   │   ├── administration/   ListUsers, GetUser, UpdateUserRoles
│   │   └── seeding/          SeedUsers
│   └── out/
│       ├── Lookup.java
│       ├── persistence/      UserReader, IdempotencyStore
│       │   └── writing/      UserRegistrationWriter, UserRolesWriter, UserDeletionWriter, SeedUserWriter
│       ├── security/         PasswordHasher, TokenIssuer
│       ├── events/           EventDispatcher
│       └── seeding/          UserSeedSource
└── usecases/             IdempotencyCheck, IdempotentRequest, OutgoingEvents, RegistrationPreparer
    └── …                 account/, authentication/, administration/, seeding/   (las mismas carpetas que ports/in)

infrastructure/
├── in/
│   └── http/             IdentityHttpApi, IdentityRoutes
│       ├── access/       HttpRole, TokenVerifier, RequestAttributes
│       ├── answer/       ApiProblem, UserAccountResponse, UserAccountPageResponse, LoginResponse
│       ├── endpoint/     RegisterUserHandler, AuthenticateUserHandler, GetCurrentUserHandler,
│       │                 DeleteCurrentUserHandler, ListUsersHandler, GetUserHandler, UpdateUserRolesHandler
│       └── parsing/      RequestParser, QueryParser, JsonBody, FieldErrors
├── out/                  # espejo 1-a-1 de ports/out
│   ├── events/           EventEnvelopes, OutboxStore, OutboxEntry, SnsOutboxPublisher, OutboxRelay
│   ├── security/         Pbkdf2PasswordHasher, EncodedHash, NimbusTokenIssuer
│   ├── seeding/          JsonUserSeedSource
│   └── persistence/      IdentityTable, IdentityTableSetup, DynamoUserReader, DynamoIdempotencyStore
│       ├── item/         UserItems, AttributeValues
│       ├── listing/      UserListing, UserCursor
│       ├── transaction/  TransactionItems, TransactionRetrier
│       └── writing/      DynamoUserRegistrationWriter, DynamoUserRolesWriter, DynamoUserDeletionWriter,
│                         DynamoSeedUserWriter
├── health/               HealthCheck, ProbeResult, HealthCheckHandler
│   └── probe/            DynamoDbHealthCheck (crítico), SnsHealthCheck
├── aws/                  AwsClients, StartupWait
├── logging/              JsonLogEncoder, CorrelationScope
├── security/             JwtSecretPolicy
└── config/               ServiceConfig, AwsConfig, SeedConfig, Environment, AwsResources, OpenedResources,
                          Persistence, DemoUserSeeding, HttpAssembly, IdentityApplication
```

El outbox se reparte por lo que puede fallar: `OutboxStore` es la única clase de `out/events` que habla con DynamoDB, `SnsOutboxPublisher` solo envía a SNS y `OutboxRelay` decide cuándo se reintenta. `IdentityTable` y `EventEnvelopes` tienen cada una su formato de fecha aunque hoy coincidan: uno es parte de las claves guardadas y el otro del contrato AsyncAPI, y cambian por motivos distintos.

El registro y la siembra comparten `RegistrationPreparer`, que calcula el hash, crea la cuenta y envuelve sus eventos sin guardar nada; cada caso de uso decide después con qué puerto la guarda.

Hay un puerto de escritura por operación (alta, cambio de roles, baja y siembra) porque cada una la usa un solo caso de uso y es una transacción distinta. Cada adaptador de `writing/` declara las posiciones de sus propios ítems para leer los motivos de cancelación. `TokenIssuer` devuelve el `AccessToken` de `ports/in/authentication`: es el mismo dato, con una sola redacción en `toString`.

La huella de `Idempotency-Key` es el SHA-256 de `longitud:valor|longitud:valor` (correo y nombre, nunca la contraseña), a diferencia de `reservations` y `rides`. Un test fija su valor exacto para que las claves ya guardadas se sigan reconociendo.

El código se parece al de `reservations`, pero tres piezas se comportan distinto a propósito: `TransactionRetrier` reintenta un `TransactionConflict` aunque además falle una condición, `TokenVerifier` no exige `iat` y `JsonBody` no es un `record`, para que su `toString` no muestre la contraseña del cuerpo.

**`profiles`:**

```text
architecture/
├── model/
│   ├── profile/          Profile (Active | Deleted, Action), ProfilePatch, PatchField, UserId, EmailAddress,
│   │                     FullName, PhoneNumber, VehicleType, ZoneId
│   ├── access/           Role, RoleSet, Caller (Human | Service), ServiceId
│   ├── ParseResult.java
│   └── TransitionResult.java
├── ports/
│   ├── in/
│   │   ├── profile/      GetMyProfile, UpdateMyProfile, DeleteMyProfile, GetProfileByUserId
│   │   └── events/       ApplyUserRegistered          # lo dispara el bus, no un usuario
│   └── out/
│       ├── Lookup.java
│       ├── persistence/  ProfileReader, ProfileWriter, ProcessedEvents
│       └── zones/        ZoneCatalog
└── usecases/             profile/, events/
```

**`reservations`:**

```text
architecture/
├── model/
│   ├── reservation/      ReservationId, UserId, ZoneId, RideId, CancellationReason, ReservationFilter, PageRequest
│   │   └── lifecycle/    Reservation (ActiveReservation | CancelledReservation | ExpiredReservation |
│   │                     ConvertedReservation), ReservationDetails, ReservationWindow, ReservationChange,
│   │                     DomainEvent (VehicleReserved | ReservationCancelled | ReservationExpired)
│   ├── vehicle/          VehicleId, VehicleType, VehicleState
│   │   └── hold/         VehicleHold (ActiveHold | EmptyHold)
│   ├── access/           Role, RoleSet, Caller (Human | Service), ServiceId
│   ├── IdFormat.java
│   ├── ParseResult.java
│   └── TransitionResult.java
├── ports/
│   ├── in/
│   │   ├── reservation/  CreateReservation, GetReservation, ListReservations, CancelReservation, GetVehicleHold
│   │   ├── expiration/   ExpireReservations
│   │   └── events/       ApplyRideStarted, ApplyRideFinished
│   └── out/
│       ├── Lookup.java
│       ├── persistence/  ReservationReader, ReservationWriter, IdempotencyStore, ProcessedEvents
│       │   ├── expiration/   ExpirationWriter, ExpirationCandidates
│       │   └── ride/     RideEventWriter, RideStartedPlan, RideStartedEffect
│       ├── availability/ AvailabilityCatalog
│       └── events/       EventDispatcher
└── usecases/             IdempotencyCheck, IdempotentRequest, OutgoingEvents
    ├── reservation/      GetReservationUseCase, ListReservationsUseCase, GetVehicleHoldUseCase, InlineExpiration
    │   ├── create/       CreateReservationUseCase, CreationReplay, HeldLocks, VehicleCheck, ReservationDraft,
    │   │             ReservationRecorder
    │   └── cancel/       CancelReservationUseCase, CancellationReplay, CancellationRecorder, CancellationRefusal
    ├── expiration/       ExpireReservationsUseCase, CandidateExpiration, ExpirationSweep, SweepBudget
    └── events/           ApplyRideFinishedUseCase
        └── started/      ApplyRideStartedUseCase, RideStartedContext, RideStartedContextLoader, RideMarkers,
            │             HeldReservation, RideStartedPlanAccumulator
            └── rule/     RideStartedRule (Strategy/OCP) y sus reglas componibles, HoldRelease

infrastructure/
├── in/
│   ├── http/             ReservationsHttpApi, ReservationRoutes
│   │   ├── access/       HttpRole, TokenVerifier, RequestAttributes
│   │   ├── answer/       ApiProblem, ReservationResponse, ReservationPageResponse, VehicleHoldResponse,
│   │   │                 ExpirationBatchResponse
│   │   ├── endpoint/     CreateReservationHandler, CancelReservationHandler, ExpireReservationsHandler,
│   │   │                 ListReservationsHandler, GetReservationHandler, GetVehicleHoldHandler
│   │   └── parsing/      RequestParser, QueryParser, JsonBody, FieldErrors
│   └── events/           SqsEventConsumer, EventTranslator, EventFields, RideEventDispatcher,
│                         MalformedEventException
├── out/                  availability/, events/                              # espejo 1-a-1 de ports/out
│   └── persistence/      ReservationsTable, DynamoReservationReader, DynamoReservationWriter,
│       │                 DynamoExpirationCandidates, DynamoExpirationWriter, DynamoRideEventWriter,
│       │                 DynamoIdempotencyStore, DynamoProcessedEvents
│       ├── item/         ReservationItems, HoldItems, RideItems, AttributeValues
│       ├── listing/      ReservationListing, ListingPage, IndexQuery, ReservationCursor
│       └── transaction/  TransactionItems, TransactionRetrier
├── health/               HealthCheck, ProbeResult, HealthCheckHandler
│   └── probe/            DynamoDbHealthCheck (crítico), SnsHealthCheck, SqsHealthCheck, AvailabilityHealthCheck
├── aws/                  AwsClients, StartupWait
├── logging/              JsonLogEncoder
├── security/             JwtSecretPolicy
├── http/
│   ├── client/           HttpDependencyClient, HttpClientSettings, TimedExchange
│   └── context/          RequestContext, RequestContextHolder
└── config/               ServiceConfig, AwsResources, OpenedResources, Persistence, RuntimeComponents,
                          ReservationsApplication
```

Hay un puerto de escritura por motivo de cambio: crear y cancelar (`ReservationWriter`), caducar (`ExpirationWriter`) y aplicar eventos de viaje (`RideEventWriter`). Cada uno tiene su adaptador en `out/persistence`.

En HTTP hay un handler por puerto de entrada, en lugar de un único `ReservationHandlers` con los seis casos de uso. `ReservationRoutes` solo asocia cada URL con su handler y sus roles; la autenticación y los errores siguen en `ReservationsHttpApi`, y `RequestAttributes` guarda y lee quién llama y el `correlationId`. Es una alternativa a agrupar en `*ActionHandlers` / `*QueryHandlers` para cuando un grupo sigue siendo grande; `identity` también la usa y `rides` mantiene `RideHandlers`.

La huella de `Idempotency-Key` es el texto `campo:campo:…` que se guarda en DynamoDB, sin SHA-256 y con `:` en lugar del `|` de `rides`, para que las claves ya guardadas se sigan reconociendo.

**`rides`:**

```text
architecture/
├── model/
│   ├── ride/             RideId, UserId, ReservationId, ZoneId, DistanceKm, RideFilter, PageRequest
│   │   ├── lifecycle/    Ride (ActiveRide | FinishedRide), RideDetails, RideCompletion, RideChange,
│   │   │                 DomainEvent (RideStarted | RideFinished)
│   │   └── pricing/      RidePricingStrategy, PerMinutePricingStrategy, PerMinuteTariff, Money
│   ├── vehicle/          VehicleId, VehicleType, VehicleState
│   ├── access/           Role, RoleSet, Caller (Human | Service), ServiceId
│   ├── IdFormat.java
│   ├── ParseResult.java
│   └── TransitionResult.java
├── ports/
│   ├── in/
│   │   └── ride/         StartRide, FinishRide, GetRide, ListRides
│   └── out/
│       ├── Lookup.java
│       ├── persistence/  RideReader, RideWriter, IdempotencyStore
│       ├── availability/ AvailabilityCatalog
│       ├── reservations/ ReservationsCatalog
│       ├── zones/        ZonesCatalog
│       └── events/       EventDispatcher
└── usecases/             IdempotencyCheck, IdempotentRequest, OutgoingEvents
    └── ride/             GetRideUseCase, ListRidesUseCase
        ├── start/        StartRideUseCase, ReservationCheck, VehicleCheck, RideStartRecorder
        └── finish/       FinishRideUseCase, RideFinishRecorder

infrastructure/
├── in/
│   └── http/             RidesHttpApi, RideHandlers
│       ├── access/       HttpRole, TokenVerifier
│       ├── answer/       ApiProblem, RideResponse
│       └── parsing/      RequestParser, QueryParser
├── out/                  availability/, reservations/, zones/, events/       # espejo 1-a-1 de ports/out
│   └── persistence/      RidesTable, DynamoRideReader, DynamoRideWriter, DynamoIdempotencyStore
│       ├── item/         RideItems
│       ├── listing/      RideListing, RideCursor
│       └── transaction/  TransactionRetrier
├── health/               HealthCheck, ProbeResult, HealthCheckHandler
│   └── probe/            DynamoDbHealthCheck, SnsHealthCheck, HttpServiceHealthCheck
├── aws/                  AwsClients, StartupWait
├── logging/              JsonLogEncoder
├── security/             JwtSecretPolicy
├── http/
│   ├── client/           HttpDependencyClient, HttpClientSettings, TimedExchange
│   └── context/          RequestContext, RequestContextHolder
└── config/               ServiceConfig, AwsResources, RuntimeComponents, RidesApplication
```

La tarifa es una regla de negocio, así que el patrón Strategy (`AGENTS.md` §5.4) vive en `model/ride/pricing`. `HttpDependencyClient` está en `infrastructure/http/client/` porque lo comparten los adaptadores de `availability`, `reservations` y `zones`: pone el plazo, los reintentos y las cabeceras de las tres llamadas.

La huella de `Idempotency-Key` es el texto `campo|campo|…` que se guarda en DynamoDB; no lleva SHA-256 como en `incidents`, para que las claves ya guardadas se sigan reconociendo.

**`incidents`:**

```text
architecture/
├── model/
│   ├── incident/         IncidentId, IncidentFilter, PageRequest, MaintenanceOrderRequest, RelayClaim…
│   │   ├── lifecycle/    Incident (ActiveIncident | Resolved | Rejected), ActiveIncident (Open | InProgress),
│   │   │                 ActionRejection, IncidentReport
│   │   ├── action/       IncidentAction (StartAction | ResolveAction | RejectAction | RetryRelayAction)
│   │   ├── handling/     Handling (Assigned | Unassigned)
│   │   └── type/         IncidentType (WithOrder | WithoutOrder)
│   ├── relay/            DeliveryResult, ClaimResult, RelayError, MaintenanceReason, MaintenanceOrderId
│   │   └── lifecycle/    MaintenanceRelay (NotApplicable | Pending | Linked | Failed),
│   │                     Pending (Queued | Sending | Waiting | Relaunched), RetryPolicy
│   ├── vehicle/          VehicleId, VehicleType, ZoneId, ReportedVehicle
│   ├── access/           Role, RoleSet, Permission, UserId, ServiceId
│   │   └── caller/       Caller (HumanCaller | ServiceCaller)
│   ├── parse/            ParseResult (Valid | Invalid)
│   └── TransitionResult.java
├── ports/
│   ├── in/
│   │   ├── incident/     ReportIncident, GetIncident, ListIncidents
│   │   ├── action/       PerformIncidentAction
│   │   └── relay/        RelayPendingIncidents, RelayOutcome          # lo dispara un temporizador, no un usuario
│   └── out/
│       ├── Lookup.java
│       ├── persistence/  IncidentReader, IncidentWriter, RelayQueue, IdempotencyStore
│       ├── availability/ VehicleCatalog
│       └── maintenance/  MaintenanceOrders, OpenOrderReply, ActiveOrderReply, MaintenanceFailure
└── usecases/             incident/, action/, relay/

infrastructure/
├── in/
│   ├── http/             IncidentsHttpApi, IncidentsHttpServer, IncidentHandlers, ActionHandlers, AccessControl, TokenVerifier…
│   │   ├── access/       RouteAccess (PublicRoute | PermittedRoute)
│   │   ├── answer/       Answer (Resource | ApiProblem), ApiResponse
│   │   └── parsing/      Parsed (ParsedValue | ParsedErrors)
│   └── scheduling/       RelayScheduler (SweepTiming), OutcomeLogEntry
├── out/                  persistence/, availability/, maintenance/    # espejo 1-a-1 de ports/out
├── health/               HealthCheck, HealthCheckHandler, DynamoDbHealthCheck (crítico),
│                         HttpServiceHealthCheck (availability y maintenance)
├── aws/                  AwsClients, StartupWait
├── logging/              JsonLogEncoder, CorrelationScope
├── security/             JwtSecret, ServiceTokenIssuer
├── http/                 TimedHttpClient, CorrelationFilter, CurrentRequest…
│   └── reply/            HttpReply (Received | NoReply)
└── config/               ServiceConfig, ServiceAssembly, IncidentsApplication
```

`incidents` se aparta del resto en dos puntos, aprobados por el responsable del bloque A:

- **Jerarquías selladas en dos niveles.** Los estados con más comportamiento comparten reglas propias y tienen una interfaz sellada intermedia: `ActiveIncident` (`Open`, `InProgress`), que forma parte de `Incident`, y `Pending` (`Queued`, `Sending`, `Waiting`, `Relaunched`), que forma parte de `MaintenanceRelay`. Como exige D3, cada estado está en su fichero y cada familia en su subcarpeta.
- **`RetryPolicy` en `architecture/model/relay/lifecycle`**, junto a los estados que la usan, y no en `infrastructure` como en `reservation-expiration`. Allí repite una llamada técnica. En el relé, el número de intentos y las esperas deciden cuándo se da por fallido el envío y qué ve el usuario, así que son una regla de negocio. Los reintentos técnicos de `availability` siguen en su adaptador (`LookupRetries`).

`infrastructure/in/scheduling/` es un adaptador de entrada más: un temporizador llama a `ports/in/relay` igual que `in/http` llama al resto de casos de uso.

**`reservation-expiration` (Lambda):**

```text
architecture/
├── model/
│   └── expiration/       ExpirationBatch, ExpirationRunSummary
├── ports/
│   ├── in/
│   │   └── expiration/   RunExpirationSweep
│   └── out/
│       └── reservations/ ReservationsExpirationClient
└── usecases/
    └── expiration/       RunExpirationSweepUseCase

infrastructure/
├── in/
│   └── lambda/           ExpirationEventAdapter                # adaptador primario puro (sin imports de config)
├── out/
│   └── reservations/     HttpReservationsExpirationClient
├── http/                 RetryPolicy
├── security/             JwtSecretPolicy, ServiceTokenIssuer
├── logging/              JsonLogEncoder
└── config/               LambdaConfig, LambdaComponents, ReservationExpirationHandler  # entrypoint AWS + Shared.INSTANCE
```

Los nombres de carpeta son decisiones de diseño y se eligen con el mismo cuidado que los nombres de clase. Un cambio de estructura se refleja en este ADR.

### D3 · Agregados como jerarquía sellada: los estados ilegales no se pueden representar

El agregado **es** su máquina de estados. Cada estado es un `record` que solo tiene los campos que le corresponden e implementa las transiciones que admite:

```java
public sealed interface UserAccount permits ActiveAccount, DeletedAccount {
    TransitionResult<ActiveAccount, Action> replaceRoles(RoleSet newRoles, Instant now);
    TransitionResult<DeletedAccount, Action> delete(Instant now);
}

public record ActiveAccount(UserId userId, EmailAddress email, PasswordHash passwordHash, RoleSet roles,
                            long version, Instant createdAt, Instant updatedAt) implements UserAccount { … }

public record DeletedAccount(UserId userId, RoleSet roles, long version,
                             Instant createdAt, Instant updatedAt, Instant deletedAt) implements UserAccount { … }
```

- **Desaparecen** el `enum Status` de `model`, los `Optional` de los campos que dependen del estado, el `switch` de coherencia del constructor y las clases `UserAccountState` y `ProfileState`. `DeletedAccount` no tiene campos de datos personales (PII), así que no puede contenerlos.
- **`Action` se mantiene** (`UPDATE_ROLES`, `DELETE_ACCOUNT`, `UPDATE_PROFILE`, `DELETE_PROFILE`), porque la respuesta 409 necesita saber qué se rechazó.
- **Un estado que siempre admite la transición lo declara en su firma.** En `identity`, `ActiveAccount.replaceRoles` y `ActiveAccount.delete` devuelven `TransitionResult.Transitioned<…>` (retorno covariante). Quien ya sabe que la cuenta está activa no escribe una rama `Rejected` imposible; quien solo tiene un `UserAccount` sigue obligado a tratarla.
- **Las invariantes de valor se quedan** en el constructor compacto: `version >= 1`, `!updatedAt.isBefore(createdAt)` y `!deletedAt.isBefore(createdAt)`. Son reglas de dominio, no comprobaciones defensivas.
- **Métodos de fábrica con nombre de negocio:**
  - `ActiveAccount.register(...)` devuelve `AccountChange(ActiveAccount, List<DomainEvent>)`.
  - `Profile.fromRegistration(...)` devuelve un `Profile.Active`.
  - `Profile.tombstone(userId, now)` devuelve un `Profile.Deleted` y cubre la baja que llega antes que `UserRegistered`.
- **Bloqueo optimista unificado:** `long version`, empezando en **1**, en los dos servicios. Coincide con `profiles.yaml` (`version`, `minimum: 1`). Sustituye al `rowVersion` (que empezaba en 0) de `identity`.
- **El estado en el contrato HTTP** (`"ACTIVE"` / `"DELETED"`) lo obtiene `infrastructure` con un `switch` exhaustivo sobre el tipo. El filtro `GET /users?status=` se expresa como `UserFilter.State { ACTIVE, DELETED }`, en `model/account`.

**Dónde va cada subtipo** (sustituye, en lo que difiera, a los ejemplos anidados de D3 y D7; las reglas completas están en [`convenciones.md`](../convenciones.md) §4.1):

- Si ningún subtipo tiene cuerpo (`TransitionResult`, los `Result` de los puertos), van anidados en la interfaz.
- Si alguno tiene métodos, constantes o constructor compacto, todos van en ficheros propios y la familia en su subcarpeta. Los estados de un agregado quedan así uno por fichero.
- Se aplica a `incidents`, `rides`, `reservations` e `identity`. `profiles` conserva los subtipos anidados hasta que se refactorice.

### D4 · Transición ilegal: se devuelve un resultado, no se lanza una excepción (provisional)

Las transiciones devuelven `TransitionResult<T, A> = Transitioned(T value) | Rejected(A action, String reason)`. `Rejected` no lleva el agregado actual dentro del modelo, porque el caso de uso ya lo tiene. El caso de uso hace un `switch` exhaustivo y lo traduce a su `Result.InvalidState(current, action, reason)` de `ports/in`, de modo que el adaptador HTTP obtiene `currentState` con el mismo `switch` exhaustivo de D3 (sin cadenas fijadas a mano) y lo convierte en `409`.

> **Pendiente de confirmar con el profesor.** [`AGENTS.md`](../../AGENTS.md) §5.3 exige *lanzar* un `InvalidStateTransitionError` tipado. Esta decisión se desvía de forma literal. Si se exige la excepción, el cambio afecta a las transiciones del modelo, a los casos de uso (pasan de `switch` a captura), a los `Result` de `ports/in`, a los handlers HTTP y a los tests. No afecta a la estructura de este ADR.

**Nota sobre reintentos de bloqueo optimista en bajas idempotentes (`DELETE /auth/me`, `DELETE /profiles/me`):** los reintentos con *backoff* exponencial y *jitter* de `AGENTS.md` §6.4 aplican a fallos transitorios de red en `infrastructure`. En los casos de uso de baja idempotente, si una escritura concurrente dispara `ConcurrentUpdate` o una carrera con `UserRegistered`, el caso de uso realiza un reintento acotado e inmediato (hasta 5 intentos) para converger a `204` sin exponer un `409` no contemplado en el contrato; si persiste la contención extrema, lanza `IllegalStateException`, que el manejador global de errores inesperados traduce en `500 /problems/internal` (definido en [`convenciones.md`](../convenciones.md) §6, no en `common.yaml`).

### D5 · Value objects: `record`, una única fuente de reglas, `parse` sin rutas de campo

- **Todos los value objects son `record`.** Una clase con constructor `private` obligaría a escribir a mano `equals`, `hashCode` y `toString` en unos 15 tipos. `RawPassword` y `NewPassword` sobrescriben `toString` para no mostrar la contraseña.
- **Una sola función de validación por value object.** La llaman tanto el constructor compacto (que lanza una excepción si falla) como `parse` (que devuelve un resultado). Las reglas nunca se duplican.
- **`parse(raw)` no recibe `field`.** Devuelve `ParseResult<T> = Valid(T value) | Invalid(String reason)`. Para colecciones, en `identity` `RoleListParser.parse(List<String>)` distingue la lista ausente o vacía (`ParseRolesResult.InvalidList`) de los errores de sus elementos (`InvalidItems`, con un `ItemError(int index, String reason)` por cada uno). `profiles` conserva `RoleSet.parse`, que devuelve los dos casos como `ItemError`, hasta que se refactorice. El adaptador HTTP (`infrastructure/in/http/parsing/RequestParser`) construye la ruta (`"roles[" + i + "]"`) y acumula todos los errores para la respuesta RFC 7807.
- **Contraseñas: dos tipos, dos políticas**, para que el compilador garantice la política de registro:
  - `RawPassword`: 1..128 caracteres. Para el login (`AuthenticateUser`).
  - `NewPassword`: 8..128 caracteres. Para el registro y la siembra (`RegisterUser.Command`, `SeedUsers`, `PasswordHasher.hash(NewPassword)`).

  Los límites coinciden con `identity.yaml`.

### D6 · Nulos: se valida una vez en la frontera y no se comprueba dentro

- **Se usa `Objects.requireNonNull` solo en:**
  1. Los constructores de inyección de dependencias (casos de uso, adaptadores y composición), para que la aplicación falle al arrancar si falta una pieza.
  2. Los adaptadores de `infrastructure` que reciben datos de librerías externas (Jackson, DynamoDB, claims del JWT).
- **No se usa en:** `Command`, `Result`, `Outcome`, `execute`, métodos de fábrica, métodos de los value objects ni métodos internos.
- **Por qué es suficiente.** Toda entrada externa se convierte en tipos fuertes en la frontera, y ningún `parse` devuelve un value object nulo. Los estados ilegales no se pueden representar (D3), y los resultados cerrados (`Result` y `Lookup` sellados) eliminan los `Optional.get()`. Un `null` dentro de `architecture` solo puede venir de un error de programación. Desde Java 14, el `NullPointerException` indica la expresión exacta que era nula, y los tests unitarios lo detectan.
- **NullAway queda aplazado** (JSpecify `@NullMarked` + Error Prone). Garantizaría lo mismo en tiempo de compilación sin cambiar ninguna clase: solo los `package-info.java` y el POM padre. Se reconsiderará si, durante el refactor, aparecen nulos dentro del núcleo.

### D7 · Quién llama: `Caller = Human | Service`

```java
public sealed interface Caller permits Caller.Human, Caller.Service {
    RoleSet roles();
    record Human(UserId userId, RoleSet roles) implements Caller { … }
    record Service(ServiceId serviceId, RoleSet roles) implements Caller { … }
}
```

- Está en `model/access/`. Las reglas "solo un administrador humano gestiona cuentas o consulta perfiles ajenos" (`Caller.isHumanAdmin()`) y "un usuario humano solo actúa sobre su propio `userId`" (`Caller.isHumanWithRole(Role.USER)` en la frontera HTTP, y *pattern matching* directo `instanceof Caller.Human human && human.hasRole(Role.USER)` en los casos de uso propios para extraer `userId` sin *casts*) se evalúan **en la frontera HTTP (`beforeMatched`)** —de modo que un token `svc-*` con entrada inválida reciba `403` antes de validar parámetros o cuerpo (`400`)— y **de nuevo en cada caso de uso** como defensa en profundidad sin conocimiento alguno de HTTP ni JWT.
- Sustituye a `AuthenticatedPrincipal`. Desaparecen el `subject.startsWith("svc-")` y el `switch (principal.asUserId())` que se repetía en cinco casos de uso. `ServiceId` sigue el patrón `^svc-[a-z0-9-]+$`.
- **Frontera HTTP** (`infrastructure/in/http`), de acuerdo con [`common.yaml`](../contracts/openapi/common.yaml) y con `ZonesApiIntegrationTest.aTokenWithoutAnOfficialRoleIs403`:
  - firma o `exp` inválidos, o un `sub` que no es `usr-*` ni `svc-*` → **401**;
  - token válido sin ningún rol oficial, o con roles que no autorizan la ruta → **403** `/problems/forbidden`;
  - solo con al menos un rol oficial se construye el `Caller` (`RoleSet` nunca está vacío).

### D8 · Fuera de `architecture`: verificación del JWT y health check

- **`TokenVerifier` deja de ser un puerto** en `identity` y en `profiles`. Ningún caso de uso lo usa: lo usa el middleware HTTP antes de construir el `Caller`. Pasa a `infrastructure/in/http`.
- **`TokenIssuer` se queda** en `identity/architecture/ports/out/security`, porque lo usa `AuthenticateUserUseCase`.
- **El health check es entero de `infrastructure/health/`.** Se eliminan `CheckHealth`, `CheckHealthUseCase` y `DependencyHealthCheck` de `architecture`.
  - Funcionamiento interno: una interfaz `HealthCheck` que devuelve `ProbeResult = Up | Down(String reason)`, una implementación por dependencia y un `HealthCheckHandler` que las ejecuta.
  - **Cada comprobación tiene un timeout explícito ($\le 2\text{ s}$) y se ejecutan en paralelo** con un plazo total acotado ($\le 2\text{ s}$, inferior al `--timeout=3s` del `HEALTHCHECK` del `Dockerfile`), de modo que una dependencia no crítica colgada nunca provoque un reinicio del contenedor (`AGENTS.md` §6.4).
  - El cuerpo HTTP solo admite `UP`/`DOWN` por dependencia (`common.yaml`). El motivo del fallo se registra como `WARN` en el log JSON con el `correlationId`.

### D9 · Búsquedas en `ports/out`: `Lookup` sellado en lugar de `Optional`

Las búsquedas por clave (`UserReader.findById`, `findByEmail`, `ProfileReader.findById`) devuelven `Lookup<T> = Found(T value) | NotFound`. Así el caso de uso hace un `switch` exhaustivo sobre `Lookup` y sobre los estados del agregado, sin `isPresent()` ni `get()`. Es el mismo estilo que los `Result` y `Outcome` que ya existen.

### D10 · `ProfilePatch` sin *withers* en producción y borrado ilegal irrepresentable

En producción, `ProfilePatch` solo lo construye `RequestParser` a partir del JSON. Para garantizar en compilación que solo los campos opcionales (`phone`, `preferredVehicleType`, `homeZoneId`) admiten `null` explícito (`Clear`), `PatchField<T>` define la subinterfaz sellada `PatchField.NonNull<T> = Unchanged | Set` (usada por `fullName` y `notificationsEnabled`), mientras que `PatchField<T> = Unchanged | Clear | Set` se reserva para los campos borrables. Si los tests necesitan métodos de construcción más cómodos, van en `src/test/`.

## Consecuencias

A favor:

- **El compilador impide los estados ilegales**: una cuenta o un perfil borrados no pueden tener datos personales, y un registro no puede usar una contraseña que incumpla la política.
- **Mucho menos ruido**: desaparecen el `switch` de coherencia, las clases `*State`, los `Optional` de los agregados y la mayoría de los `requireNonNull`. Las comprobaciones que quedan son reglas de dominio.
- **`architecture` contiene solo negocio**: nada de JWT, HTTP, health checks ni rutas JSON.
- **La estructura explica el servicio**: los nombres de las carpetas de `ports/in` y `usecases` describen sus capacidades, y la correspondencia `ports/out` ↔ `infrastructure/out` indica dónde está cada implementación.
- **Se puede llevar a TypeScript y Rust** (`AGENTS.md` §1.2): `architecture/{model,ports,usecases}` + `infrastructure/{in,out}` se corresponde directamente con carpetas de TypeScript y módulos de Rust.

En contra:

- **Divergencia temporal**: hasta el refactor, el repositorio tiene dos estructuras (esta y la de `zones`/`maintenance`). Quien pase de un servicio a otro tiene que conocer las dos.
- **La correspondencia entre carpetas hay que mantenerla**: si `ports/in/X` y `usecases/X` se desincronizan, la estructura engaña. En los cinco servicios se verifica automáticamente en cada ejecución de tests con `ArchitectureBoundariesTest` (ver Pendiente 2).
- **Rehidratar es algo más laborioso**: el adaptador de DynamoDB decide qué `record` construir (`Active` o `Deleted`) según el estado guardado, en lugar de rellenar un único `record` con `Optional`.
- **Sin NullAway**, que no haya nulos dentro de `architecture` depende de la disciplina en la frontera y de los tests, no del compilador.

## Desviaciones respecto a `AGENTS.md` y `convenciones.md`

| Norma | Qué dice | Qué hace este ADR | Qué hay que hacer |
|---|---|---|---|
| `AGENTS.md` §4 | `domain/ application/ infrastructure/ interfaces/` | `architecture/{model, ports, usecases}` + `infrastructure/{in, out, health, config}` | Actualizar §4 cuando se apruebe el refactor |
| `AGENTS.md` §5.3 | Lanzar `InvalidStateTransitionError` tipado | `TransitionResult.Rejected` (D4) | **Confirmar con el profesor** antes de tomarlo como referencia |
| `convenciones.md` §4 | Puertos en `application/port/`, handlers en `interfaces/http/` | `architecture/ports/{in,out}`, adaptadores en `infrastructure/{in,out}` | Actualizar §4 en el refactor |
| `convenciones.md` §1 | `requireNonNull` en todas las dependencias, validación en el constructor compacto | Igual en dependencias y constructores; prohibido en `Command`, `Result`, `execute` y métodos de fábrica (D6) | Añadir la política de D6 |
| `convenciones.md` §5 (State) | `sealed interface` de estado con un *singleton* por estado | El agregado es la jerarquía sellada (D3) | Actualizar la fila del patrón State |
| [ADR-005](ADR-005-dynamodb-y-outbox.md) | `rowVersion` | `version`, empezando en 1 | Unificar el nombre en el refactor |

## Pendiente

1. **D4:** confirmar con el profesor si `TransitionResult.Rejected` es aceptable o si §5.3 se aplica literalmente.
2. ~~**Comprobar la estructura automáticamente**: evaluar tests de ArchUnit para las reglas de D1 y la correspondencia entre carpetas de D2.~~ **Resuelto en los cinco servicios del bloque A:** se comprueba con un test JUnit puro (`ArchitectureBoundariesTest`) sin añadir ninguna dependencia nueva a `services/pom.xml` (`convenciones.md` §3). Verifica D1 completo (pureza de `architecture/**`, `model` ↛ `ports`/`usecases`, `ports/in` ↛ `ports/out`, `infrastructure/in` ↛ `infrastructure/out|health|config`, `infrastructure/out` ↛ `infrastructure/in|health|config`, ningún paquete fuera de `infrastructure/config` importa `infrastructure/config`, y `infrastructure/out/X` ↛ `infrastructure/out/Y` salvo las dos excepciones documentadas del outbox), la correspondencia de subcarpetas de D2 (`ports/in/X` ↔ `usecases/X` y `ports/out/X` ↔ `infrastructure/out/X`) y D6 (`requireNonNull` solo en constructores DI).
3. ~~**`ZoneCatalog.checkExists(zoneId, bearerHeader, correlationId)`** recibe una cabecera HTTP (`bearerHeader`) en un puerto de `architecture`. Hay que decidir cómo se propaga la credencial hacia `zones` sin meter conceptos de transporte en el puerto.~~ **Resuelto en `profiles`:** el puerto queda como `ZoneCatalog.checkExists(ZoneId)` sin cabeceras ni JWT (coherente con D1 y D8). `HttpZoneCatalog` recibe por constructor un `Supplier<RequestContext>` (dependencia explícita, no lectura global oculta) respaldado por `infrastructure/http/RequestContextHolder`, que `ProfilesHttpApi` rellena en `before` y limpia en `after` (análogo al `MDC` de SLF4J en `convenciones.md` §10). Requisito explícito: la llamada a `zones` se ejecuta en el mismo hilo síncrono de la petición HTTP; en tests unitarios se inyecta una lambda constante.

## Alternativas descartadas

- **`domain/application/infrastructure/interfaces`** (estructura actual del repositorio): se descarta para estos servicios en favor del estilo de la asignatura (`architecture` + `infrastructure`). Se usa `model` en lugar de `domain`.
- **Agregado como `record` con `Status` + `Optional` + clase `*State` aparte**: obliga a comprobar al ejecutar lo que el tipo puede garantizar al compilar.
- **Builders para los agregados**: cuando todos los campos son obligatorios, un builder permite olvidar uno y solo se detecta al ejecutar. Los métodos de fábrica con nombre de negocio expresan mejor la intención.
- **Value objects como clase con constructor `private`**: hay que escribir a mano `equals`, `hashCode` y `toString` sin ganar nada frente a un `record` cuyo constructor compacto valida.
- **Un solo `RawPassword` con `validate(raw, minLength)`**: el tipo no garantizaría la política de registro, dependería de quién lo creó.
- **Criterio de subcarpetas por número de ficheros** ("de 3 a 8", "nunca una carpeta de un fichero"): obliga a meter ficheros en carpetas que no les corresponden (por ejemplo, `SeedUsers` en `account/`) y oculta la estructura lógica del servicio.
- **Health check como `record HealthProbe(name, critical, BooleanSupplier)`**: oculta el timeout de cada comprobación y pierde el motivo del fallo que va al log.
