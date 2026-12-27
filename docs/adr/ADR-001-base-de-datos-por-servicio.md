# ADR-001 · Base de datos por servicio

- **Estado:** principio arquitectónico **vigente** ([`AGENTS.md`](../../AGENTS.md) §1.1.2); su formalización como ADR-001 y el mapa de tablas cuentan con la **aprobación del bloque C** y quedan pendientes de revisión de los bloques B y D en el PR de contratos del bloque A.
- **Relacionados:** [ADR-004](ADR-004-propiedad-estado-vehiculo.md), [ADR-005](ADR-005-dynamodb-y-outbox.md), [ADR-007](ADR-007-reservas-sin-doble-reserva.md) y [`docs/datamarts/README.md`](../datamarts/README.md).

## Contexto

UrbanMove está compuesto por **15 microservicios atómicos** repartidos entre 4 bloques de trabajo independientes (A, B, C y D), **5 funciones AWS Lambda**, un **Data Lake en S3** organizado en 3 capas (`raw`, `trusted`, `curated`) y **7 Data Marts** (`AGENTS.md` §1.1.1 y §2).

Si varios microservicios o Lambdas leen o escriben directamente sobre las mismas tablas, aparece acoplamiento oculto a nivel de persistencia: un cambio en el esquema o en los índices de un bloque rompe a los demás, las invariantes y máquinas de estados del agregado quedan dispersas fuera de su dueño, no es posible desplegar ni escalar cada componente de forma independiente y un bloqueo o saturación en un componente secundario (como `history` o `analytics`) puede degradar la ruta crítica de reservar, iniciar o finalizar un viaje.

## Decisión

1. **Propiedad exclusiva de la persistencia por microservicio (*Database-per-Service*).** Cada uno de los 15 microservicios es el único dueño de su tabla DynamoDB `urbanmove-<servicio>` en modo *on-demand* (`PAY_PER_REQUEST`, diseño de tabla única con prefijos de `pk` e índice disperso `gsi1` detallado en [ADR-005](ADR-005-dynamodb-y-outbox.md)). Ningún otro microservicio puede consultar ni modificar esa tabla directamente, ni importar clases o modelos de otro servicio (`AGENTS.md` §4.1).
2. **Prohibición estricta de fusión o tablas compartidas.** Bajo ninguna circunstancia se fusionan ni se comparten tablas entre microservicios —en particular entre **`reservations`**, **`rides`**, **`history`**, **`maintenance`** y **`analytics`** (`AGENTS.md` §1.1.2)—. El microservicio **`history`** nunca puede implementarse como tabla secundaria ni vista dentro de otro servicio: es un servicio independiente que construye su propia proyección de solo lectura consumiendo eventos del bus (`AGENTS.md` §1.1.3; ver [`docs/architecture/history.md`](../architecture/history.md)).
3. **Separación operacional frente a analítica (CQRS / Data Lake).** Ningún microservicio operacional puede usar el Data Lake S3 (`s3://urbanmove-datalake`) ni las tablas analíticas como base de datos transaccional, ni puede depender de `analytics` o `history` en el camino crítico de operar un vehículo (`AGENTS.md` §1.1.4 y §6.4).
4. **Comunicación entre dominios únicamente por contratos explícitos:**
   - **Asíncrona (por defecto para efectos secundarios y proyecciones):** publicación de eventos del catálogo oficial en el tópico SNS `urbanmove-domain-events` hacia colas SQS dedicadas por consumidor con DLQ (`maxReceiveCount = 3`), garantizada mediante bandeja de salida transaccional (*outbox*, [ADR-005](ADR-005-dynamodb-y-outbox.md)) y consumidores idempotentes (`PROCESSED#<eventId>`).
   - **Síncrona (acotada a consultas o comandos puntuales):** llamadas REST contra el contrato OpenAPI 3.1 del servicio dueño, autenticadas con JWT (`bearerJwt`, [`common.yaml`](../contracts/openapi/common.yaml)), propagando `X-Correlation-Id`, con timeout explícito ≤ 3 s y reintentos con *backoff* exponencial y *jitter* solo ante fallos transitorios (`AGENTS.md` §6.4).
5. **Las Lambdas nunca acceden a la tabla de un microservicio operacional.** Cuando una Lambda necesita modificar estado en un microservicio operacional, invoca su API REST autenticándose con un token de servicio `svc-<lambda>` (`roles = [admin]`, firmado con `ServiceTokenIssuer`) y respetando idempotencia y reintentos:
   - `maintenance-detection` invoca `POST /maintenance-orders` con `sub = svc-maintenance-detection` e `Idempotency-Key = eventId` ([`docs/architecture/maintenance-detection.md`](../architecture/maintenance-detection.md)).
   - `reservation-expiration` (programada en EventBridge con `rate(1 minute)`) invoca `POST /reservations/expirations` con `sub = svc-reservation-expiration` (D3): es `reservations` quien transiciona las reservas vencidas a `EXPIRED`, libera sus candados y publica `ReservationExpired` por outbox ([`reservations.yaml`](../contracts/openapi/reservations.yaml)).
   - **Excepción acotada de la capa analítica (CQRS, contexto del bloque C):** las tres Lambdas analíticas (`analytics-ingestion`, `datamarts-builder`, `relocation-engine`) operan exclusivamente sobre el Data Lake S3 y el almacenamiento analítico del bloque C sin tocar ninguna tabla operacional. En concreto, `urbanmove-analytics` (ver [`docs/datamarts/README.md`](../datamarts/README.md) §2.3) es la proyección materializada de lectura de los 7 Data Marts con **un único escritor** (`datamarts-builder` a partir de S3 `trusted/`, escribiendo tanto los cierres en `curated/` como la proyección en DynamoDB) y **dos lectores de solo lectura** (el servicio `analytics` y la Lambda `relocation-engine`, ambos dentro del bloque C). Para disparar recolocaciones, `relocation-engine` publica `DemandHotspotDetected` en el bus SNS y es el servicio `relocation` quien crea la orden en `urbanmove-relocation`.

### Mapa de propiedad de persistencia

| Bloque | Microservicio | Tabla DynamoDB propia | Datos que posee (resumen) |
|---|---|---|---|
| **A** | `identity` | `urbanmove-identity` | Cuentas (`USER#`), unicidad de correo (`EMAIL#`), contador atómico de admins activos (`META#ACTIVE_ADMINS`), roles, `IDEMPOTENCY#`, `OUTBOX#` |
| **A** | `profiles` | `urbanmove-profiles` | Datos personales, preferencias y baja lógica (`PROFILE#`), `PROCESSED#` |
| **A** | `reservations` | `urbanmove-reservations` | Reservas (`RESERVATION#`), candados `VEHICLE#…#HOLD` y `USER#…#HOLD`, marcador de viaje activo `VEHICLE#…#RIDE` y lápida `RIDE_ENDED#`, `IDEMPOTENCY#`, `OUTBOX#`, `PROCESSED#` |
| **A** | `rides` | `urbanmove-rides` | Viajes (`RIDE#`), candados `VEHICLE#…#RIDE` y `USER#…#RIDE`, tarifas calculadas, `IDEMPOTENCY#`, `OUTBOX#` |
| **A** | `incidents` | `urbanmove-incidents` | Incidencias (`INCIDENT#`), relé persistente a mantenimiento (`RELAY#`), `IDEMPOTENCY#` |
| **B** | `inventory` | `urbanmove-inventory` | Activos de flota, metadatos de compra, estado administrativo (`RETIRED`), `IDEMPOTENCY#`, `OUTBOX#`, `PROCESSED#` |
| **B** | `availability` | `urbanmove-availability` | Proyección de estado operativo (`AVAILABLE`, `RESERVED`, `IN_USE`, `LOW_BATTERY`, `WITHDRAWN`, `RETIRED`, [ADR-004](ADR-004-propiedad-estado-vehiculo.md)), `PROCESSED#` |
| **B** | `zones` | `urbanmove-zones` | Catálogo de zonas permitidas (`ZONE#`), restricciones de aparcamiento y metadatos geográficos |
| **B** | `telemetry` | `urbanmove-telemetry` | Última lectura de batería, ubicación, kilómetros y usos desde el último servicio, `OUTBOX#`, `PROCESSED#` |
| **B** | `acquisitions` | `urbanmove-acquisitions` | Órdenes de compra y alta de nuevos vehículos, `IDEMPOTENCY#`, `OUTBOX#` |
| **B** | `maintenance` | `urbanmove-maintenance` | Órdenes de mantenimiento (`ORDER#`), candado `VEHICLE#…#ACTIVE`, estados de taller ([ADR-004](ADR-004-propiedad-estado-vehiculo.md)), `IDEMPOTENCY#`, `OUTBOX#` |
| **B** | `relocation` | `urbanmove-relocation` | Órdenes de recolocación (`ORDER#`), candado `ROUTE#…#ACTIVE`, `IDEMPOTENCY#` (clave `eventId` del hotspot), `OUTBOX#` |
| **C** | `history` | `urbanmove-history` | Proyección histórica independiente de solo lectura (`EVENTS`, `VEHICLE#`, `USER#`), `PROCESSED#` |
| **C** | `analytics` *(lectura)* / `datamarts-builder` *(escritura)* | `urbanmove-analytics` | Proyección preagregada de los 7 Data Marts (excepción CQRS del bloque C: único escritor `datamarts-builder` desde S3 `trusted/` hacia `curated/` y DynamoDB; lectores `analytics` y `relocation-engine`) |
| **D** | `notifications` | `urbanmove-notifications` | Registro de alertas emitidas o simuladas a usuarios y operaciones, `PROCESSED#` |

**Almacenamiento de la capa analítica (separado de los servicios operacionales):**

- **Data Lake S3 (`s3://urbanmove-datalake`):** capas `raw/`, `trusted/` y `curated/` escritas únicamente por las Lambdas del bloque C (`analytics-ingestion` y `datamarts-builder`; ver [`docs/datamarts/README.md`](../datamarts/README.md)).
- **Deduplicación de ingesta (`urbanmove-analytics-dedup`):** tabla auxiliar privada de la Lambda `analytics-ingestion` (`PROCESSED#<eventId>`) para garantizar idempotencia entre `raw/` y `trusted/`.

## Consecuencias

**A favor:**

- **Autonomía por bloque:** cada equipo (A, B, C, D) diseña, indexa y evoluciona su tabla DynamoDB sin coordinar migraciones de esquema con los otros bloques.
- **Despliegue y escalado independientes:** cada microservicio escala sus réplicas ECS sin estado y su capacidad DynamoDB `PAY_PER_REQUEST` según su propio perfil de tráfico.
- **Aislamiento de fallos y degradación elegante (`AGENTS.md` §6.4):** una caída o retraso en `history`, `analytics` o `notifications` nunca bloquea ni interrumpe reservas o viajes.
- **Invariantes protegidas en un único sitio:** toda mutación pasa por los casos de uso y la máquina de estados del servicio propietario, sin escrituras paralelas por la puerta trasera.
- **Pruebas independientes y reproducibles:** cada servicio ejecuta su suite de integración con Testcontainers y LocalStack levantando únicamente su propia tabla.

**En contra:**

- **Sin *JOINs* ni transacciones ACID entre servicios:** las vistas combinadas se construyen como proyecciones asíncronas (`availability`, `history`, `profiles`, los 7 Data Marts) o mediante lecturas REST puntuales con timeout y gestión de `503 /problems/dependency-unavailable`.
- **Consistencia eventual entre proyecciones:** existe una breve ventana entre que se confirma una escritura en el productor (`identity`, `reservations`, `rides`, `maintenance`) y que se refleja en `profiles`, `availability` o `history`.
- **Sobrecarga de fiabilidad en cada servicio:** cada productor necesita patrón *outbox* transaccional ([ADR-005](ADR-005-dynamodb-y-outbox.md)) e `Idempotency-Key`, y cada consumidor debe mantener su control de `PROCESSED#<eventId>`.
- **Compensación explícita en carreras entre dominios:** cuando dos servicios operan sobre el mismo recurso con tablas separadas (como `reservations` y `rides`), no basta un bloqueo compartido en base de datos; hace falta diseñar lecturas consistentes y compensación por evento ([ADR-007](ADR-007-reservas-sin-doble-reserva.md)).

## Alternativas descartadas

- **Base de datos relacional compartida con un esquema (*schema*) por servicio:** aunque sobre el papel separa las tablas por nombre o esquema, en la práctica invita a hacer *JOINs* cruzados entre dominios, acopla las migraciones entre bloques, introduce un punto único de fallo y cuello de botella y obliga a mantener una instancia RDS activa en AWS Academy con coste por hora ([ADR-005](ADR-005-dynamodb-y-outbox.md)).
- **Fusionar servicios con datos relacionados** (unir `reservations` y `rides` en un mismo servicio o tabla, o incrustar `history` como tabla secundaria dentro de los servicios operacionales): contraviene directamente las reglas obligatorias de [`AGENTS.md`](../../AGENTS.md) §1.1.2 y §1.1.3, rompe la independencia de despliegue y mezcla ciclos de vida y patrones de carga distintos.
- **Acceso directo desde las Lambdas a las tablas DynamoDB de los microservicios operacionales** (por ejemplo, que `reservation-expiration` modificase `urbanmove-reservations` o que `maintenance-detection` escribiese en `urbanmove-maintenance`): rompe el encapsulamiento del agregado, duplica las reglas de validación y transición de estado en dos módulos distintos, acopla la Lambda al diseño físico de claves (`pk`, `gsi1`, candados, `outbox`) y dificulta mantener una idempotencia y trazabilidad homogéneas.
