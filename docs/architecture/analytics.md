# Servicio `analytics` (API Analítica sobre los 7 Data Marts)

Bloque C. Código en [`services/analytics/`](../../services/analytics) y contrato REST OpenAPI 3.1 en [`docs/contracts/openapi/analytics.yaml`](../contracts/openapi/analytics.yaml) (puerto local `8089`).

Es un microservicio independiente de **solo lectura** (`AGENTS.md` §1.1.4 y §2, [ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-003](../adr/ADR-003-pila-java-javalin.md), [ADR-005](../adr/ADR-005-dynamodb-y-outbox.md) y [ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md)) que expone el resumen ejecutivo y las consultas filtradas/paginadas sobre los 7 Data Marts materializados por `datamarts-builder` en la tabla DynamoDB `urbanmove-analytics`. No publica ni consume eventos y nunca bloquea el camino crítico operacional.

---

## Secuencia Principal (`GET /analytics/...`)

```mermaid
sequenceDiagram
    participant UI as operational-dashboard
    participant API as AnalyticsHttpApi + TokenVerifier
    participant PAR as AnalyticsHandlers + RequestParser
    participant UC as Get*DataMartUseCase
    participant DDB as Dynamo*MartReader -> urbanmove-analytics

    UI->>API: GET /analytics/... (Bearer JWT + X-Correlation-Id)
    API->>API: before -> extraer/generar X-Correlation-Id al MDC
    API->>API: TokenVerifier -> Caller (Human | Service) + RoleSet
    alt Token ausente o invalido
        API-->>UI: 401 RFC 7807 + X-Correlation-Id
    else Autenticado
        API->>PAR: Parsear y acumular todos los errores de query
        alt Query invalida
            PAR-->>UI: 400 /problems/validation (errors[])
        else Query valida
            PAR->>UC: execute(Query)
            alt Rol no autorizado
                UC-->>UI: 403 /problems/forbidden
            else Rol autorizado
                UC->>DDB: Query por pk/sk o gsi1 (timeout <= 3 s)
                alt Sin datos para el periodo
                    DDB-->>UI: 200 OK con items: [] o summary vacio
                else Datos encontrados
                    DDB-->>UI: 200 OK JSON + X-Correlation-Id
                end
            end
        end
    end
```

---

## Arquitectura Hexagonal (ADR-008)

La separación estricta de paquetes está verificada por [`ArchitectureBoundariesTest.java`](../../services/analytics/src/test/java/com/urbanmove/analytics/architecture/ArchitectureBoundariesTest.java):

```text
com.urbanmove.analytics/
├── architecture/                          # Java 21 puro (cero frameworks/SDK)
│   ├── model/
│   │   ├── access/                        # Caller (Human | Service), Role, RoleSet, ServiceId, UserId
│   │   ├── common/                        # ZoneId, ZoneRef, VehicleType, PeriodType, PeriodId, TimeSlotLabel, RelocationStrategy, InstantRange
│   │   ├── summary/                       # AnalyticsSummary (con fallback empty())
│   │   └── {demand,fleet,maintenance,operations,rides,reservations,users}/
│   ├── ports/
│   │   ├── in/{summary,demand,fleet,maintenance,operations,rides,reservations,users}/
│   │   └── out/persistence/               # SummaryReader + 7 *MartReader + Lookup<T>
│   └── usecases/{summary,demand,fleet,maintenance,operations,rides,reservations,users}/
└── infrastructure/
    ├── aws/                               # AwsClients (UrlConnectionHttpClient, <= 3 s), StartupWait
    ├── config/                            # AnalyticsApplication (composición manual), ServiceConfig
    ├── health/                            # HealthCheckHandler (paralelo <= 2 s) + DynamoDbHealthCheck
    ├── in/http/                           # AnalyticsHttpApi, AnalyticsHandlers, RequestParser, TokenVerifier, ApiProblem, DTOs
    ├── logging/                           # JsonLogEncoder (JSON con correlationId)
    ├── out/persistence/                   # AnalyticsTable, AnalyticsItems, UserCursor, 8 lectores DynamoDB
    └── security/                          # JwtSecretPolicy
```

---

## Endpoints y Matriz de Autorización

| Endpoint | Roles permitidos | Parámetros y valores por defecto | Comportamiento clave |
|---|---|---|---|
| `GET /health` | *(público)* | — | Comprueba `dynamodb` (`describeTable`) en paralelo (`<= 2 s`) → `200 UP` / `503 DOWN` |
| `GET /analytics/summary` | `maintenance`, `admin` | `periodType` (`DAY`), `period` (opcional → último) | Lee `DM_SUMMARY#<periodType>#<period>` (`SUMMARY#META`); devuelve resumen a cero si no existe |
| `GET /analytics/datamarts/users` | `admin` *(Human o Service)* | `periodType` (`DAY`), `period`, `sortBy` (`ridesCount`), `limit` (`1..200`, `50`), `cursor` | Métricas sin PII ordenadas y paginadas con cursor Base64URL (`nextCursor`) |
| `GET /analytics/datamarts/reservations` | `maintenance`, `admin` | `periodType` (`DAY`), `period`, `zoneId`, `vehicleType` | Tasa de expiración, cancelación, no uso y conversión |
| `GET /analytics/datamarts/rides` | `maintenance`, `admin` | `periodType` (`DAY`), `period`, `originZoneId`, `destinationZoneId`, `vehicleType`, `timeSlot` | Matriz origen-destino por franja horaria UTC |
| `GET /analytics/datamarts/fleet` | `maintenance`, `admin` | `zoneId`, `vehicleType` | Instantánea `DM_FLEET#CURRENT`; `ZoneRef.NONE` se serializa como `zoneId: null` |
| `GET /analytics/datamarts/maintenance` | `maintenance`, `admin` | `periodType` (`DAY`), `period`, `zoneId`, `vehicleType` | Pendientes, motivos de retirada, trabajos y MTTR |
| `GET /analytics/datamarts/operations` | `maintenance`, `admin` | `periodType` (`DAY`), `period`, `sourceZoneId`, `targetZoneId`, `vehicleType`, `strategy` | Órdenes de recolocación creadas vs completadas y demora |
| `GET /analytics/datamarts/demand` | `maintenance`, `admin` | `grain` (`ZONE_HOUR_TYPE`), `zoneId`, `vehicleType`, `from`, `to`, `onlyHotspots` (`false`) | `ZONE_HOUR_TYPE` o `ZONE_HOUR` (`vehicleType: null`); consulta GSI1 si hay rango y `onlyHotspots=true` |

---

## Diseño DynamoDB y Alineación con `datamarts-builder`

* `AnalyticsTable` y `AnalyticsItems` comparten el esquema de tabla única `urbanmove-analytics` (`pk` S, `sk` S, índice `gsi1` sobre `gsi1pk` S / `gsi1sk` S).
* Las claves horarias de `dm_demand` (`DM_DEMAND#HOUR#<utcMillis>` y `DM_DEMAND#HOTSPOTS#<utcMillis>`) usan formato UTC fijo con milisegundos (`yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`) y los atributos `timeSlotStart` / `timeSlotEnd` exactamente igual que `DynamoAnalyticsMartStore`.
* Cuando se omite `period`, los lectores resuelven `META#LATEST_PERIOD#<periodType>` (`sk = LATEST`) antes de consultar la partición del mart.

---

## Variables de Entorno y Despliegue

| Variable | Obligatoria | Defecto | Descripción |
|---|---|---|---|
| `JWT_SECRET` | Sí | — | Secreto HS256 (mínimo 32 bytes; redactado en logs) |
| `PORT` | No | `8080` | Puerto HTTP de Javalin (`8089` mapeado en `docker-compose.yml`) |
| `AWS_REGION` | No | `us-east-1` | Región AWS |
| `AWS_ENDPOINT_URL` | No | *(vacío)* | Endpoint LocalStack (`http://localstack:4566` en local) |
| `DYNAMODB_TABLE` | No | `urbanmove-analytics` | Tabla DynamoDB única |
| `DYNAMODB_CREATE_TABLE` | No | `false` | `"true"` en local para autoprovisionar la tabla si falta |
