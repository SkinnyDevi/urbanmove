# UrbanMove

> Autores: Félix M.V., Mohamed O.H.Z., Cristina S.M., Joel S.A.

Sistema distribuido de movilidad urbana: flota de bicicletas y patinetes eléctricos repartida por zonas de Las Palmas de Gran Canaria. Proyecto final de **Computación en la Nube** (ULPGC).

Incluye reservas y viajes de usuarios, tareas de mantenimiento y recolocación de la flota, un bus de eventos, un Data Lake en S3 con 7 data marts y la generación automática de órdenes de recolocación a partir de la demanda.

Las reglas de arquitectura y de código están en [`AGENTS.md`](AGENTS.md).

## Estructura

| Carpeta | Contenido |
|---|---|
| [`services/`](services/README.md) | 15 microservicios Java (Javalin). `zones` es la plantilla que copian los demás. |
| `lambdas/` | 5 funciones AWS Lambda en Java. |
| `apps/` | [App de usuario](apps/user-app/README.md), [app de mantenimiento](apps/maintenance-app/README.md) (TypeScript) y dashboard operativo. |
| [`tools/`](tools/README.md) | Validador de contratos, generador de datos sintéticos, visor de mapa, simulador de telemetría, Locust. |
| `infra/terraform/` | Infraestructura como código para LocalStack (*dev*) y AWS Academy (*prod*). |
| `infra/local/` | Scripts del entorno local: bus de eventos en LocalStack (tópico SNS y colas SQS con DLQ) y despliegue de las Lambdas. |
| `docs/` | Contratos, arquitectura, ADR y data marts (ver abajo). |

## Pila

- **Java 21** con **Javalin 7**, AWS SDK v2 (DynamoDB, SNS), Jackson, Nimbus JOSE (JWT), Logback. Sin framework de inyección ([ADR-003](docs/adr/ADR-003-pila-java-javalin.md)).
- **Una base de datos por servicio** (ADR-001): **DynamoDB** con escrituras condicionales y bandeja de salida de eventos ([ADR-005](docs/adr/ADR-005-dynamodb-y-outbox.md)). Todos los servicios usan DynamoDB, también `zones`.
- **Eventos**: SNS + SQS con DLQ (ADR-002), con el envelope de [`docs/contracts/asyncapi`](docs/contracts/asyncapi/README.md).
- **Local**: Docker Compose con **LocalStack 4.14.0** (DynamoDB, SNS, SQS, Lambda…).
- **AWS Academy**: ECR + ECS Fargate, Lambda, S3, SNS/SQS, EventBridge y CloudWatch, desplegados con Terraform y `LabRole`.

## Arrancar en local

Necesitas Docker y Java 21 (IntelliJ trae Maven).

```bash
cp .env.example .env            # rellena JWT_SECRET (y HOST_UID/HOST_GID si `id -u`/`id -g` != 1000; nunca se sube al repo)
docker compose up -d --build
docker compose ps               # todos los servicios deben acabar en "healthy"
curl localhost:8081/health      # servicio inventory
curl localhost:8082/health      # servicio availability
curl localhost:8083/health      # servicio zones
curl localhost:8084/health      # servicio maintenance
curl localhost:8085/health      # servicio relocation
curl localhost:8086/health      # servicio telemetry
curl localhost:8087/health      # servicio acquisitions
curl localhost:8088/health      # servicio history
curl localhost:8091/health      # servicio identity
curl localhost:8092/health      # servicio profiles
curl localhost:8093/health      # servicio reservations
curl localhost:8094/health      # servicio rides
curl localhost:8095/health      # servicio incidents
# App de usuario (user-app): abre http://localhost:8096 en el navegador
# App del técnico (maintenance-app): abre http://localhost:8090 en el navegador
```

Demo con la flota en movimiento (el simulador manda telemetría y van apareciendo órdenes de mantenimiento):

```bash
docker compose --profile demo up -d telemetry-simulator
docker compose logs -f telemetry-simulator
```

Tests:

```bash
cd services && mvn test         # microservicios (los de integración necesitan Docker)
cd lambdas && mvn test          # Lambdas Java (maintenance-detection, analytics-ingestion, reservation-expiration)
cd tools && mvn test            # contratos, generador
cd apps/user-app && npm ci && npm test && npm run test:contract   # app de usuario
```

## Documentación

| Documento | Qué explica |
|---|---|
| [`docs/contracts/openapi/`](docs/contracts/openapi/README.md) | Contratos REST (OpenAPI 3.1) |
| [`docs/contracts/asyncapi/`](docs/contracts/asyncapi/README.md) | Los 14 eventos de dominio (13 del enunciado + `VehicleRetired`, ADR-006) y su envelope |
| [`docs/architecture/identity.md`](docs/architecture/identity.md) | Registro, login, formato del JWT, tokens de servicio y siembra de cuentas |
| [`docs/architecture/profiles.md`](docs/architecture/profiles.md) | Consumo idempotente de `UserRegistered`, preferencias, validación en `zones`, baja lógica y reproceso de DLQ |
| [`docs/architecture/reservations-rides.md`](docs/architecture/reservations-rides.md) | Reservas sin doble reserva, viajes, transacciones DynamoDB, carreras 5A/5B, compensación y reproceso de DLQ |
| [`docs/architecture/reservation-expiration.md`](docs/architecture/reservation-expiration.md) | Lambda programada en EventBridge que dispara la expiración de reservas vencidas y reproceso de su DLQ |
| [`docs/architecture/incidents.md`](docs/architecture/incidents.md) | Incidencias de los usuarios y relé en segundo plano que abre la orden en `maintenance` |
| [`docs/architecture/vehicle-state-machine.md`](docs/architecture/vehicle-state-machine.md) | Estados del vehículo: qué evento provoca cada cambio y qué servicio lo valida |
| [`docs/architecture/maintenance-detection.md`](docs/architecture/maintenance-detection.md) | Lambda que abre sola las órdenes por batería baja, y cómo reprocesar su DLQ |
| [`docs/adr/`](docs/adr) | Decisiones de arquitectura |
| [`docs/practicas-aws.md`](docs/practicas-aws.md) | Qué práctica de clase se usa en cada parte del proyecto |

## Reparto por bloques

| Bloque | Ámbito |
|---|---|
| A | Usuarios y transacciones: identity, profiles, reservations, rides, incidents, Lambda de expiración, app de usuario |
| B | Flota y operaciones: inventory, availability, zones, telemetry, acquisitions, maintenance, relocation, Lambda de detección de mantenimiento, app de mantenimiento |
| C | Datos y analítica: history, analytics, Data Lake, 7 data marts, Lambdas de ingesta, data marts y recolocación |
| D | Plataforma: notifications, Terraform, ECR/ECS, CI/CD, CloudWatch, dashboard |
