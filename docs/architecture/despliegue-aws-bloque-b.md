# Despliegue en AWS del bloque B: lo que necesita Terraform

Documento para el bloque D. Recoge todo lo que los servicios del bloque B necesitan en AWS Academy
para funcionar igual que en local. La fuente es `docker-compose.yml`, `infra/local/localstack/init-aws.sh`
y el `ServiceConfig` de cada servicio.

**Idea clave:** el código no cambia entre LocalStack y AWS. Es la misma imagen; solo cambian las variables
de entorno. En AWS **no hay que definir** `AWS_ENDPOINT_URL`, `AWS_ACCESS_KEY_ID` ni `AWS_SECRET_ACCESS_KEY`:
sin ellas el SDK usa los endpoints reales y las credenciales del `LabRole` de la tarea o de la Lambda.

## 1. Resumen de los 7 servicios

Todos escuchan en el puerto **8080** dentro del contenedor y exponen `GET /health`.

| Servicio | Imagen (contexto `services/`) | Tabla DynamoDB | Publica en SNS | Lee de SQS | Llama por HTTP a |
|---|---|---|---|---|---|
| zones | `zones/Dockerfile` | `urbanmove-zones` | no | no | nadie |
| availability | `availability/Dockerfile` | `urbanmove-availability` | no | `availability-queue` | nadie |
| inventory | `inventory/Dockerfile` | `urbanmove-inventory` | sí | `inventory-queue` | nadie |
| maintenance | `maintenance/Dockerfile` | `urbanmove-maintenance` | sí | no | nadie |
| relocation | `relocation/Dockerfile` | `urbanmove-relocation` | sí | `relocation-queue` | nadie |
| telemetry | `telemetry/Dockerfile` | `urbanmove-telemetry` | sí | `telemetry-queue` | nadie |
| acquisitions | `acquisitions/Dockerfile` | `urbanmove-acquisitions` | sí | no | zones |

Construcción de una imagen: `docker build -f maintenance/Dockerfile services/` (el pom padre está en `services/`).

**Quién llama a los servicios del bloque B (deben poder resolverse por nombre dentro de la VPC):**

| Servicio B | Lo llaman |
|---|---|
| availability | reservations, rides, incidents (bloque A) y maintenance-app |
| zones | rides (bloque A), acquisitions y maintenance-app |
| maintenance | incidents (bloque A), Lambda `maintenance-detection` y maintenance-app |
| relocation, telemetry | maintenance-app |

## 2. Variables de entorno por servicio

Comunes a los 7:

| Variable | Valor en AWS | Obligatoria |
|---|---|---|
| `AWS_REGION` | `us-east-1` | no (por defecto `us-east-1`) |
| `DYNAMODB_TABLE` | nombre de su tabla (ver tabla de arriba) | no (el valor por defecto es ese nombre) |
| `DYNAMODB_CREATE_TABLE` | **no definir** (o `false`): en AWS la tabla la crea Terraform | no |
| `JWT_SECRET` | el mismo secreto que usa `identity`, al menos 32 bytes | **sí** |
| `PORT` | `8080` | no |

Específicas:

| Servicio | Variable | Valor en AWS | Obligatoria |
|---|---|---|---|
| availability | `EVENTS_QUEUE_URL` | URL de `availability-queue` | **sí** |
| availability | `FLEET_SEED_FILE` | `classpath:seed/vehicles.json` (carga los 100 vehículos de la demo) | no |
| inventory | `EVENTS_TOPIC_ARN` | ARN de `urbanmove-domain-events` | **sí** |
| inventory | `EVENTS_QUEUE_URL` | URL de `inventory-queue` | **sí** |
| inventory | `FLEET_SEED_FILE` | `classpath:seed/vehicles.json` | no |
| maintenance | `EVENTS_TOPIC_ARN` | ARN del tópico | **sí** |
| relocation | `EVENTS_TOPIC_ARN` | ARN del tópico | **sí** |
| relocation | `HOTSPOT_QUEUE_URL` | URL de `relocation-queue` | **sí** |
| relocation | `ORDER_DEADLINE_MINUTES` | `120` | no |
| telemetry | `EVENTS_TOPIC_ARN` | ARN del tópico | **sí** |
| telemetry | `EVENTS_QUEUE_URL` | URL de `telemetry-queue` | **sí** |
| telemetry | `BATTERY_LOW_THRESHOLD` | `15` | no |
| telemetry | `FLEET_SEED_FILE` | `classpath:seed/vehicles.json` | no |
| acquisitions | `EVENTS_TOPIC_ARN` | ARN del tópico | **sí** |
| acquisitions | `ZONES_URL` | URL interna de zones, p. ej. `http://zones:8080` | **sí** |

Opcionales con valor por defecto, no hace falta definirlas: `SQS_WAIT_SECONDS=20`, `OUTBOX_RELAY_SECONDS=5`,
`ZONES_SEED_FILE=classpath:seed/zones.json` (zones siempre carga sus 8 zonas al arrancar).

## 3. Tablas DynamoDB

Las 7 tablas tienen la misma forma:

| Propiedad | Valor |
|---|---|
| Facturación | `PAY_PER_REQUEST` |
| Clave primaria | `pk` (String, HASH), sin clave de ordenación |
| GSI | `gsi1`: `gsi1pk` (String, HASH) + `gsi1sk` (String, RANGE), proyección `ALL` |
| TTL | atributo `expiresAt` (claves de idempotencia y eventos procesados) |

**Excepción:** `urbanmove-zones` solo tiene `pk`; no tiene GSI ni TTL.

## 4. Bus de eventos (SNS + SQS)

- Un tópico SNS: `urbanmove-domain-events`.
- Una cola por consumidor, `<nombre>-queue`, cada una con su DLQ `<nombre>-dlq` y
  `RedrivePolicy` con `maxReceiveCount = 3`.
- Suscripción SNS→SQS con `RawMessageDelivery = true` y `FilterPolicy` sobre el atributo de mensaje
  `eventType` (los productores ya lo envían como `MessageAttribute`).

Colas del bloque B:

| Cola | FilterPolicy `eventType` |
|---|---|
| `availability-queue` | VehiclePurchased, VehicleReserved, ReservationCancelled, ReservationExpired, RideStarted, RideFinished, VehicleBatteryLow, VehicleWithdrawnForMaintenance, VehicleReturnedToService, RelocationOrderCompleted, VehicleRetired |
| `telemetry-queue` | VehiclePurchased, RideFinished, RelocationOrderCompleted, VehicleReturnedToService |
| `inventory-queue` | VehiclePurchased, VehicleWithdrawnForMaintenance, VehicleReturnedToService |
| `relocation-queue` | DemandHotspotDetected |
| `maintenance-detection-queue` | VehicleBatteryLow |

(Las colas de otros bloques, `history`, `notifications`, `profiles` y `analytics-ingestion`, están en el mismo
`init-aws.sh`.)

**Diferencias con LocalStack que Terraform tiene que cubrir:**

1. **Política de cada cola SQS.** En AWS real, SNS no puede escribir en una cola si la cola no lo permite.
   Cada cola necesita un `aws_sqs_queue_policy` que permita `sqs:SendMessage` al principal
   `sns.amazonaws.com` con la condición `aws:SourceArn = <ARN del tópico>`. LocalStack no lo comprueba,
   por eso en local funciona sin ella.
2. **Visibility timeout de `maintenance-detection-queue`.** Debe ser al menos el timeout de la Lambda (30 s).
   AWS recomienda 6 veces el timeout: `visibility_timeout_seconds = 180`.

## 5. Lambda `maintenance-detection`

| Propiedad | Valor |
|---|---|
| Código | `lambdas/maintenance-detection/target/maintenance-detection.jar` (`cd lambdas && mvn package`) |
| Runtime | `java21` |
| Handler | `com.urbanmove.maintenancedetection.interfaces.MaintenanceDetectionHandler::handleRequest` |
| Memoria / timeout | 256 MB / 30 s |
| Rol | `LabRole` (`data "aws_iam_role"`) |
| Disparador | event source mapping desde `maintenance-detection-queue`, `batch_size = 5`, `function_response_types = ["ReportBatchItemFailures"]` |

Variables de entorno:

| Variable | Valor | Obligatoria |
|---|---|---|
| `MAINTENANCE_URL` | URL de maintenance alcanzable desde la Lambda | **sí** |
| `JWT_SECRET` | el mismo secreto de todos los servicios | **sí** |
| `HTTP_TIMEOUT_MS` | `3000` | no |
| `MAX_ATTEMPTS` | `3` | no |
| `SAFETY_MARGIN_MS` | `15000` | no |

**Ojo con `MAINTENANCE_URL`:** la Lambda llama a maintenance por HTTP. En local usa `http://maintenance:8080`
porque comparte la red de Docker. En AWS hay dos opciones:
- **(a)** poner la Lambda en la VPC (subredes y security group) y usar el nombre interno de maintenance
  (Service Connect o Cloud Map);
- **(b)** usar la URL de un ALB.

Las direcciones IP públicas de las tareas Fargate cambian al reiniciarse, así que no sirven.

## 6. ECS Fargate

- Una tarea y un servicio ECS por microservicio, con `cpu = 256` y `memory = 512`.
  Las imágenes ya reservan el 75 % de la memoria para el heap.
- `execution_role_arn` y `task_role_arn` = `LabRole`.
- Subredes públicas con `assign_public_ip = true` y sin NAT Gateway.
- Health check del contenedor: `wget -qO- http://localhost:8080/health` (ya está en cada `Dockerfile`).
  El arranque tarda unos 60 s.
- **Descubrimiento por nombre:** los demás servicios y la app usan URLs como `http://zones:8080`.
  Con **ECS Service Connect** (o Cloud Map) y el nombre corto de cada servicio se mantienen las mismas URLs
  que en local.
- Security group: puerto 8080 abierto solo entre servicios de la VPC.
  Hacia fuera solo se expone la maintenance-app (o el ALB).

## 7. maintenance-app (nginx)

- Imagen: `apps/maintenance-app/Dockerfile`, puerto **80**, `GET /health`.
- Reenvía `/api/<servicio>/` a `http://<servicio>:8080` para maintenance, relocation, telemetry,
  availability y zones. Necesita que esos nombres resuelvan (Service Connect o Cloud Map, como en el punto 6).
- Variable `DNS_RESOLVER`: en ECS hay que ponerla con el DNS de la VPC, `169.254.169.253`
  (en Docker vale `127.0.0.11`).

## 8. Fuera del despliegue

- `tools/telemetry-simulator` solo se usa en la demo y puede ejecutarse desde un portátil apuntando a
  telemetry (`TELEMETRY_URL`, `JWT_SECRET`) si telemetry tiene una URL accesible, por ejemplo por el ALB.
- Ningún secreto va en el repositorio: `JWT_SECRET` se inyecta como variable de entorno de la tarea, de la
  Lambda o como secreto de GitHub Actions.
