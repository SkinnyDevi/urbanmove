# Servicio `incidents` (Incidencias y Relé a `maintenance`)

Bloque A. Código en [`services/incidents/`](../../services/incidents) y contrato REST en [`docs/contracts/openapi/incidents.yaml`](../contracts/openapi/incidents.yaml) (puerto local `8095`).

Es un microservicio independiente ([ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-005](../adr/ADR-005-dynamodb-y-outbox.md) y [ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md)) que guarda las incidencias que reportan los usuarios sobre los vehículos (averías, vandalismo, problemas de bloqueo y vehículos desaparecidos) y pide a `maintenance` la orden que corresponda.

* **Eventos publicados y consumidos:** ninguno. El catálogo de eventos es cerrado y no tiene uno de incidencias, así que la orden se pide por HTTP (decisión D8 del [plan del bloque A](../plan-bloque-a.md)).
* **`availability`, síncrono:** al reportar, `GET /availability/vehicles/{vehicleId}` comprueba que el vehículo existe y da su tipo y su zona. Reenvía el JWT del usuario y el `X-Correlation-Id`.
* **`maintenance`, en segundo plano:** un relé persistente abre la orden con `POST /maintenance-orders` y un token propio (`sub = svc-incidents`, `roles = [admin]`, 15 min). El usuario nunca espera a `maintenance`.

---

## Estados

### Incidencia

```mermaid
stateDiagram-v2
    [*] --> OPEN: POST /incidents
    OPEN --> IN_PROGRESS: start
    OPEN --> REJECTED: reject
    IN_PROGRESS --> RESOLVED: resolve
    IN_PROGRESS --> REJECTED: reject
    RESOLVED --> [*]
    REJECTED --> [*]
```

Cada estado es un `record` de la jerarquía sellada `Incident` y solo redefine las acciones que admite; las demás devuelven un rechazo que la API traduce a `409`. `start` asigna como técnico a quien la llama.

### Relé a `maintenance`

La API publica cuatro valores en `maintenanceRelayStatus`. `PENDING` agrupa los cuatro estados internos que se guardan en `relayState`:

```mermaid
stateDiagram-v2
    state "NOT_APPLICABLE" as NA
    state "PENDING" as P {
        [*] --> QUEUED
        QUEUED --> SENDING: intento 1
        SENDING --> WAITING: fallo transitorio
        SENDING --> SENDING: lease caducado
        WAITING --> SENDING: siguiente intento
        RELAUNCHED --> SENDING: intento 1
    }
    [*] --> P: BREAKDOWN, LOCK_ISSUE o VANDALISM
    [*] --> NA: MISSING_VEHICLE
    P --> LINKED: orden creada o ya activa
    P --> FAILED: rechazo o 5 intentos agotados
    P --> NA: incidencia cerrada antes del primer envío
    FAILED --> P: retry-relay (RELAUNCHED)
```

| Tipo de incidencia | `reason` de la orden |
|---|---|
| `BREAKDOWN`, `LOCK_ISSUE` | `BREAKDOWN` |
| `VANDALISM` | `VANDALISM` |
| `MISSING_VEHICLE` | No abre orden: no hay vehículo que reparar |

---

## Secuencias Principales

### 1. Creación de la incidencia (`POST /incidents`)

```mermaid
sequenceDiagram
    participant APP as user-app
    participant API as IncidentsHttpApi + IncidentHandlers
    participant UC as ReportIncidentUseCase
    participant AV as availability
    participant DDB as DynamoDB urbanmove-incidents

    APP->>API: POST /incidents (JWT user + Idempotency-Key)
    API->>API: Verificar token y permiso, validar cabecera y cuerpo
    API->>UC: execute(Command)
    UC->>DDB: GetItem consistente de la clave de idempotencia
    alt Clave ya usada con la misma petición
        UC-->>API: 200 con la incidencia en su estado actual
    else Clave ya usada con otra petición
        UC-->>API: 409 idempotency-key-reused
    else Clave nueva
        UC->>AV: GET /availability/vehicles/{vehicleId} (JWT del usuario)
        alt 404
            UC-->>API: 404 not-found
        else Sin respuesta útil tras los reintentos
            UC-->>API: 503 dependency-unavailable
        else 200 con tipo y zona
            UC->>DDB: TransactWriteItems (clave + incidencia + relé)
            alt Guardado
                UC-->>API: 201 (relé PENDING, o NOT_APPLICABLE y sin elemento de relé)
            else Otras escrituras simultáneas lo impiden
                UC-->>API: 503 dependency-unavailable + Retry-After 1
            end
        end
    end
```

La incidencia y su relé se guardan en la misma transacción, así que no puede quedar una incidencia sin su relé ni un relé sin incidencia.

### 2. Relé a `maintenance`

```mermaid
sequenceDiagram
    participant S as RelayScheduler
    participant UC as RelayPendingIncidentsUseCase
    participant DDB as DynamoDB urbanmove-incidents
    participant M as maintenance

    loop Cada 5 s, hasta 10 relés por barrido
        S->>UC: execute(1)
        UC->>DDB: Query gsi1 (RELAY, vencidos) y GetItem de la incidencia
        UC->>DDB: Reclamar el intento (SENDING, lease 30 s, condición version)
        Note over UC,DDB: El intento queda contado antes de llamar.<br/>Si otra réplica se adelanta, se omite.
        UC->>M: POST /maintenance-orders (Idempotency-Key fija, token svc-incidents)
        alt 201 o 200
            M-->>UC: maintenanceOrderId
            UC->>DDB: LINKED y borrar el relé pendiente
        else 409 active-order-exists
            M-->>UC: existingOrderId
            opt Respuesta sin existingOrderId
                UC->>M: GET /maintenance-orders?vehicleId=...&status=activos
            end
            UC->>DDB: LINKED a la orden activa y borrar el relé pendiente
        else Fallo transitorio (sin respuesta, 408, 429, 5xx o respuesta ilegible)
            alt Quedan intentos
                UC->>DDB: WAITING con el error y el siguiente instante
            else Era el quinto intento
                UC->>DDB: FAILED y borrar el relé pendiente
            end
        else Rechazo (otro 4xx)
            UC->>DDB: FAILED y borrar el relé pendiente
        end
    end
```

* **Sin órdenes duplicadas.** La `Idempotency-Key` es un UUID calculado a partir del `incidentId`, igual en todos los envíos, también tras `retry-relay`. Si el proceso cae después de llamar y antes de guardar el resultado, el lease caduca y el siguiente envío recupera la misma orden.
* **Varias incidencias del mismo vehículo** se enlazan a su única orden activa: el `409` cuenta como éxito.
* **`409` sin orden activa.** Si la orden se cierra entre las dos llamadas, el intento cuenta como fallo transitorio.
* **`FAILED`** deja un log `ERROR` con el `correlationId` de la incidencia. Un administrador lo relanza con `POST /incidents/{incidentId}/retry-relay`, que empieza otro ciclo de 5 intentos. Solo se puede con la incidencia sin cerrar.

### 3. Cierre con el relé pendiente (`/resolve` y `/reject`)

```mermaid
sequenceDiagram
    participant T as Técnico
    participant UC as PerformIncidentActionUseCase
    participant DDB as DynamoDB urbanmove-incidents
    participant R as Relé

    T->>UC: POST /incidents/{incidentId}/resolve o /reject
    UC->>DDB: GetItem consistente de la incidencia
    alt Relé nunca enviado (QUEUED)
        UC->>DDB: TransactWriteItems (clave + incidencia cerrada + borrar relé)
        UC-->>T: 200 con maintenanceRelayStatus NOT_APPLICABLE
    else Relé enviado alguna vez (SENDING, WAITING o RELAUNCHED)
        UC->>DDB: TransactWriteItems (clave + incidencia cerrada + relé)
        UC-->>T: 200 con maintenanceRelayStatus PENDING
        R->>DDB: Continúa con la incidencia cerrada hasta LINKED o FAILED
    else Relé LINKED, FAILED o NOT_APPLICABLE
        UC->>DDB: TransactWriteItems (clave + incidencia cerrada)
        UC-->>T: 200 sin cambios en el relé
    end
```

Un relé que ya salió puede haber creado la orden aunque no se conozca la respuesta: cancelarlo dejaría una orden sin enlazar. **Cerrar la incidencia nunca cancela la orden**; eso se hace en `maintenance` (`POST /maintenance-orders/{orderId}/cancel`).

---

## Endpoints, Roles y Errores

Los errores siguen **RFC 7807** (`application/problem+json`) con `correlationId`, y todas las respuestas llevan `X-Correlation-Id`.

| Método y ruta | Roles | Éxito | Errores propios |
|---|---|---|---|
| `GET /health` | Público | `200` | `503` si falla `dynamodb` |
| `POST /incidents` | `user` | `201` con `Location`; `200` al repetir la clave | `404` si el vehículo no existe, `409 idempotency-key-reused`, `503` |
| `GET /incidents` | `user` (solo las suyas), `maintenance`, `admin` | `200` paginado (`limit` 1..200, por defecto 50), las más recientes primero | `403` si un `user` pide el `userId` de otro |
| `GET /incidents/{incidentId}` | Quien la reportó, `maintenance`, `admin` | `200` | `403` si es de otro usuario, `404` |
| `POST /incidents/{incidentId}/start` | `maintenance`, `admin` | `200` | `404`, `409` |
| `POST /incidents/{incidentId}/resolve` | `maintenance`, `admin` | `200` | `404`, `409` |
| `POST /incidents/{incidentId}/reject` | `maintenance`, `admin` | `200` | `404`, `409` |
| `POST /incidents/{incidentId}/retry-relay` | `admin` | `200` | `404`, `409` |

Todas las operaciones `POST` exigen `Idempotency-Key` (UUID).

| Código | `type` | Cuándo |
|---|---|---|
| `400` | `/problems/validation` | Cabecera, ruta, filtros o cuerpo no válidos, con todos los errores juntos en `errors[]`. |
| `401` | `/problems/unauthorized` | Falta el token, su firma no es válida, ha caducado o su `sub` no es `usr-*` ni `svc-*`. |
| `403` | `/problems/forbidden` | Token sin rol oficial o con un rol que no permite la operación, y **todos los tokens de servicio (`svc-*`), aunque lleven `admin`**: ningún servicio llama a esta API y el técnico debe ser una persona. Se comprueba antes de validar la entrada. |
| `404` | `/problems/not-found` | La incidencia o el vehículo no existen. |
| `409` | `/problems/invalid-state-transition` | El estado de la incidencia o el del relé no admite la acción (`currentState` y `action`). |
| `409` | `/problems/idempotency-key-reused` | La clave se usó con otra operación u otros datos. |
| `409` | `/problems/concurrent-update` | Otras escrituras simultáneas impidieron aplicar una acción tras 5 intentos. Hay que releer la incidencia. |
| `503` | `/problems/dependency-unavailable` | `POST /incidents` no creó nada: `availability` no respondió, u otras escrituras simultáneas lo impidieron. En el segundo caso lleva `Retry-After: 1`. Se puede repetir con la misma clave. |
| `500` | `/problems/internal` | Error inesperado, sin detalles técnicos en la respuesta. |

---

## Tiempos y Reintentos

| Qué | Valor | Dónde |
|---|---|---|
| Intentos del relé | 5 por ciclo | `RetryPolicy.standard` |
| Espera entre intentos | Al azar entre 0 y 30, 60, 120 y 240 s (base 30 s que se duplica, tope de 5 min, jitter completo) | `RetryPolicy.standard` |
| Lease de un intento | 30 s | `RetryPolicy.standard` |
| Pausa entre barridos | 5 s desde que termina el anterior | `RelayScheduler.SweepTiming.standard` |
| Relés por barrido | Hasta 10, de uno en uno | `RelayScheduler` |
| Llamada a `maintenance` | 3 s como máximo, cuerpo incluido, sin repetirla dentro del intento | `TimedHttpClient` |
| Consulta a `availability` | Hasta 3 llamadas de 3 s con un plazo total de 5 s; espera con jitter completo sobre una base de 100 ms | `LookupRetries.standard` |
| Llamada a DynamoDB | 2 s por intento y 3 s en total | `AwsClients` |
| Conflictos entre transacciones | 4 intentos con 20–100 ms de pausa | `TransactionRunner` |
| Peticiones y relé en curso al cerrar | 8 s | `RelayScheduler.SweepTiming.standard` |

Con 5 intentos, la cuarta espera llega como mucho a 240 s, así que el tope de 5 min no se alcanza con la política actual. Los reintentos del relé son una decisión de negocio (cuándo se da por fallido y qué ve el usuario), por eso `RetryPolicy` está en `architecture/model/relay/lifecycle`; los de `availability` son técnicos y están en su adaptador.

---

## Diseño de la Tabla DynamoDB (`urbanmove-incidents`)

Tabla única `PAY_PER_REQUEST` con clave `pk` (`S`), dos índices globales con proyección `ALL` y TTL en `expiresAt`:

| Elemento | `pk` | `gsi1pk` / `gsi1sk` | `gsi2pk` / `gsi2sk` | Contenido |
|---|---|---|---|---|
| Incidencia | `INCIDENT#<incidentId>` | `STATUS#<status>` / `<reportedAt>#<incidentId>` | `USER#<userId>` / `<reportedAt>#<incidentId>` | Reporte, `status`, `version`, datos del estado (técnico, resolución, motivo, fechas), relé (`relayState`, `relayAttempts`, `relayDueAt`, `relayLastError`, `maintenanceOrderId`) y `correlationId`. |
| Relé pendiente | `RELAY#<incidentId>` | `RELAY` / `<vencimiento>#<incidentId>` | — | `incidentId`. Solo existe mientras el relé está `PENDING`. |
| Idempotencia | `IDEMPOTENCY#<uuid>` | — | — | `fingerprint` (SHA-256 de la operación, el usuario y sus datos), `incidentId` y `expiresAt` (24 h). |

Las fechas de los índices son UTC con milisegundos y longitud fija, para que el orden del texto sea el del tiempo.

| Consulta | Índice |
|---|---|
| Incidencia por identificador y clave de idempotencia | Clave primaria, lectura consistente |
| `GET /incidents` de un `user`, o con el filtro `userId` | `gsi2`, con el resto de filtros aplicados por DynamoDB |
| `GET /incidents` de `maintenance` o `admin` sin `userId` | `gsi1`: una partición por cada estado pedido (las 4 si no se filtra), mezcladas por fecha |
| Relés vencidos | `gsi1`, partición `RELAY`, los más antiguos primero |

* **Bloqueo optimista:** cada cambio de una incidencia exige la `version` leída. El técnico, el relé y otras réplicas pueden escribir a la vez sin pisarse: quien pierde relee y vuelve a decidir.
* **Índices con retraso:** `gsi1` puede ir por detrás de la incidencia, así que el relé la lee por su clave y comprueba que sigue vencido antes de reclamarlo.

---

## Arquitectura Hexagonal (`ADR-008`)

| Zona / Paquete | Contenido |
|---|---|
| `architecture/model/` | `incident/` (con la jerarquía `Incident` en `lifecycle/`), `relay/` (con `MaintenanceRelay` y `RetryPolicy` en `lifecycle/`), `vehicle/`, `access/` (`Permission` y, en `caller/`, `Caller`) y `parse/` |
| `architecture/ports/in/`, `usecases/` | `incident/` (reportar, consultar y listar), `action/` (acciones del técnico) y `relay/` (enviar los pendientes). En la raíz de `usecases/`, lo que comparten: `IdempotencyCheck`, `IdempotentRequest` y `OptimisticWrites` (hasta 5 escrituras ante conflictos) |
| `architecture/ports/out/` | `persistence/` (`IncidentReader`, `IncidentWriter`, `RelayQueue`, `IdempotencyStore`), `availability/` (`VehicleCatalog`) y `maintenance/` (`MaintenanceOrders`) |
| `infrastructure/in/` | `http/` (API Javalin y verificación del JWT entrante) y `scheduling/` (barrido periódico del relé) |
| `infrastructure/out/` | `persistence/`, `availability/` y `maintenance/`, espejo de `ports/out` |
| `infrastructure/health/`, `http/`, `aws/`, `logging/`, `security/`, `config/` | Salud, cliente HTTP con tiempo máximo, clientes de AWS, logs JSON, secreto y firma del token propio, y composición manual |

---

## Salud, Arranque y Apagado

* **`GET /health`** comprueba las tres dependencias en paralelo, con 2 s para el conjunto. `dynamodb` (la tabla existe y está `ACTIVE`) es crítica: `503` si falla. `availability` y `maintenance` no lo son: aparecen como `DOWN` en `checks` y la respuesta sigue siendo `200`, para no reiniciar el contenedor por un fallo ajeno. El motivo va al log como `WARN`.
* **Arranque:** espera a DynamoDB hasta 2 min con pausas exponenciales y jitter (tope de 5 s), crea la tabla si `DYNAMODB_CREATE_TABLE = true`, abre el puerto HTTP y lanza el primer barrido. Si algo falla, cierra lo que ya había abierto y termina con código `1`. No necesita que `availability` ni `maintenance` estén arriba.
* **Apagado (`SIGTERM`):** deja de aceptar peticiones y de empezar relés a la vez, y da 8 s a los que están en curso antes de interrumpirlos (`docker stop` espera 10 s). Un relé interrumpido no se pierde: su lease caduca y se repite con la misma clave.

---

## Variables de Entorno (`ServiceConfig`)

| Variable | Obligatoria | Por defecto | Descripción |
|---|---|---|---|
| `PORT` | No | `8080` | Puerto HTTP del contenedor (`8095` en `docker-compose.yml`). |
| `AWS_REGION` | No | `us-east-1` | Región de DynamoDB. |
| `AWS_ENDPOINT_URL` | No | *(vacía)* | LocalStack (`http://localstack:4566`); vacía en AWS. |
| `DYNAMODB_TABLE` | No | `urbanmove-incidents` | Tabla propia del servicio. |
| `DYNAMODB_CREATE_TABLE` | No | `false` | `true` solo en local; en AWS la tabla la crea Terraform. |
| `AVAILABILITY_URL` | **Sí** | — | URL base de `availability`. |
| `MAINTENANCE_URL` | **Sí** | — | URL base de `maintenance`. |
| `JWT_SECRET` | **Sí** | — | Clave HS256 compartida, de 32 caracteres o más. Nunca aparece en los logs. |

Si una variable falta o no es válida, el servicio no arranca y el error la nombra sin mostrar su valor.

---

## Recursos Necesarios para A-17 (Terraform / AWS Academy)

1. **Tabla DynamoDB `urbanmove-incidents`:** `PAY_PER_REQUEST`, `hash_key = "pk"` (`S`), índices `gsi1` (`gsi1pk`, `gsi1sk`) y `gsi2` (`gsi2pk`, `gsi2sk`), todos `S` y con proyección `ALL`, y TTL en `expiresAt`.
2. **Servicio ECS Fargate:** `cpu = "256"`, `memory = "512"`, puerto `8080`, `execution_role_arn` y `task_role_arn` = `LabRole`, subred pública con `assign_public_ip = true` y sin NAT Gateway. *Health check* sobre `GET /health` y `stopTimeout` de 10 s o más, para que quepan los 8 s del cierre.
3. **Red:** el Security Group permite la entrada al `8080` solo desde el balanceador, y la salida hacia DynamoDB, `availability` y `maintenance`, que necesitan una URL interna estable.
4. **Configuración:** `DYNAMODB_CREATE_TABLE = "false"`, `AVAILABILITY_URL`, `MAINTENANCE_URL` y `JWT_SECRET` como secreto, nunca en el repositorio.

No necesita tópicos, colas ni reglas de EventBridge: el barrido corre dentro del servicio y admite varias réplicas, porque cada intento se reclama con una escritura condicional.

---

## Prueba de Principio a Fin

Con el entorno local arrancado y desde la raíz del repo:

```bash
bash infra/local/smoke/incident-flow.sh
```

[`incident-flow.sh`](../../infra/local/smoke/incident-flow.sh) usa los servicios reales: registra a un usuario, comprueba la orden abierta por el relé, la segunda incidencia enlazada a la misma orden, `MISSING_VEHICLE` sin orden y el cierre por un técnico. Después **para `maintenance`**, reporta otra incidencia, espera un intento fallido, lo vuelve a arrancar y comprueba que el relé se enlaza solo.

Tarda alrededor de un minuto; varía porque las esperas entre intentos son aleatorias. Al terminar cancela las órdenes que creó, así que se puede repetir. Si falla o se interrumpe, arranca `maintenance` y cancela lo que pueda; si un relé sigue pendiente pasados 2 min, avisa de que aún puede abrir una orden. También se ejecuta en `system-smoke.yml`.

`FAILED` y `retry-relay` no están en el script: los cubren los tests del módulo (`mvn -pl incidents test`).
