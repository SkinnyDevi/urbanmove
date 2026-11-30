# Ingesta analítica del Data Lake (Lambda `analytics-ingestion`)

Bloque C. Código en [`lambdas/analytics-ingestion/`](../../lambdas/analytics-ingestion).

Consume todos los eventos del bus SNS/SQS, archiva una copia inmutable en `raw/`, valida contra los esquemas AsyncAPI Draft 2020-12, deduplica por `eventId` en DynamoDB, seudonimiza PII de `UserRegistered` con SHA-256, promueve a `trusted/` y escribe registros enriquecidos por dominio en `curated/`.

## Flujo

```mermaid
sequenceDiagram
    participant BUS as SNS urbanmove-domain-events
    participant Q as SQS analytics-ingestion-queue
    participant L as Lambda analytics-ingestion
    participant RAW as S3 raw/
    participant DDB as DynamoDB urbanmove-analytics-dedup
    participant TR as S3 trusted/
    participant CUR as S3 curated/domain=.../events/
    participant DLQ as SQS analytics-ingestion-dlq

    BUS->>Q: todos los eventos (RawMessageDelivery)
    Q->>L: lote de hasta 10 mensajes
    alt JSON válido
        L->>RAW: 1. PutObject inmutable (incluidos inválidos por contrato)
        L->>L: 2. Validar AsyncAPI Draft 2020-12
        alt Contrato válido
            L->>DDB: 3. PutItem PROCESSED#eventId (attribute_not_exists)
            alt Nuevo eventId
                L->>TR: 4. SHA-256 PII + UTC + PutObject trusted/
                L->>CUR: 5. Enriquecer por dominio + PutObject curated/
                L-->>Q: ACK (el mensaje se borra)
            else Duplicado
                L-->>Q: Log INFO "Duplicate event ignored" + ACK
            end
        else Contrato inválido
            L-->>Q: Log ERROR + batchItemFailures -> DLQ tras 3 intentos
        end
    else JSON mal formado
        L-->>Q: Log ERROR (sin escribir raw/) + batchItemFailures -> DLQ tras 3 intentos
    end
```

## Decisiones

| Tema | Decisión | Por qué |
|---|---|---|
| Trazabilidad en `raw/` | Todo JSON sintácticamente válido se archiva en `raw/` incluso si falla la validación AsyncAPI (con fallback `source=unknown`, fecha UTC de ingesta y `messageId`). | Garantiza auditoría completa de cualquier evento generado; solo el JSON mal formado no parseable evita `raw/`. |
| Validación AsyncAPI | `ClasspathAsyncApiValidator` (`networknt` Draft 2020-12) empaqueta `docs/contracts/asyncapi/schemas` en el `.jar` durante el build de Maven. | Evita duplicar esquemas en Git y valida sin depender del sistema de archivos en ejecución. |
| Idempotencia | `DynamoProcessedEventStore` hace `PutItem` condicional (`attribute_not_exists(pk)`) con TTL en `expiresAt`. Si falla S3 en `trusted/` o `curated/`, ejecuta `releaseClaim` (*best effort*) y devuelve el mensaje a SQS. | SQS entrega *al menos una vez*; si falla la escritura en S3, el reintento no queda bloqueado por un claim huérfano. |
| Privacidad (PII) | `Sha256UserRegisteredPseudonymizer` normaliza `email` (`trim` + `lowercase`) y `fullName` (`trim`), calcula SHA-256 hex y elimina los campos en claro en `trusted/` y `curated/`. | `raw/` permanece inmutable para auditoría mientras `trusted/` y `curated/` quedan libres de PII en claro. |
| Coexistencia en `curated/` | `analytics-ingestion` escribe eventos enriquecidos en `curated/domain=<domain>/events/year=YYYY/month=MM/day=DD/<ts>-<eventId>.jsonl`. | Mantiene intactos `latest.json` y `<mart>.json` para los 7 Data Marts de `datamarts-builder`. |
| Fallos parciales | `ReportBatchItemFailures` + guarda de tiempo restante (`SAFETY_MARGIN_MS = 15000`). | Un mensaje inválido o un fallo transitorio no obliga a reprocesar el resto del lote. |
| Conexiones | `S3Client` (con `forcePathStyle(true)` si hay `AWS_ENDPOINT_URL`) y `DynamoDbClient` con `UrlConnectionHttpClient` y timeouts `<= 3 s`, inicializados en `AnalyticsIngestionHandler.Shared`. | Reutilización en *warm start* (`AGENTS.md` 5.1) cumpliendo los límites de timeout de `AGENTS.md` 6.4. |

## Reprocesar la DLQ (escenario de fallo 2)

```bash
# Local (LocalStack)
docker compose exec localstack awslocal sqs start-message-move-task \
  --source-arn arn:aws:sqs:us-east-1:000000000000:analytics-ingestion-dlq \
  --destination-arn arn:aws:sqs:us-east-1:000000000000:analytics-ingestion-queue

# AWS (cambia la cuenta)
aws sqs start-message-move-task \
  --source-arn arn:aws:sqs:us-east-1:<cuenta>:analytics-ingestion-dlq \
  --destination-arn arn:aws:sqs:us-east-1:<cuenta>:analytics-ingestion-queue
```

## Despliegue

**Local:** `docker compose up` compila `analytics-ingestion.jar` (servicio `lambda-build`, montando `docs/contracts/asyncapi/schemas`). Después `infra/local/localstack/init-aws.sh` crea el bucket `urbanmove-datalake`, la tabla `urbanmove-analytics-dedup` (con TTL en `expiresAt`), la función Lambda y el mapeo a `analytics-ingestion-queue`:

```bash
docker compose exec localstack awslocal logs filter-log-events --log-group-name /aws/lambda/analytics-ingestion
```

**AWS (Terraform, bloque D):**

- `aws_s3_bucket` `urbanmove-datalake` con `force_destroy = true` (`AGENTS.md` 8.4).
- `aws_dynamodb_table` `urbanmove-analytics-dedup` con `billing_mode = "PAY_PER_REQUEST"`, clave hash `pk` (`S`) y TTL en `expiresAt`.
- `aws_lambda_function` con `runtime = "java21"`, `handler = "com.urbanmove.analyticsingestion.interfaces.AnalyticsIngestionHandler::handleRequest"`, `memory_size = 256`, `timeout = 30` y `role = data.aws_iam_role.lab_role.arn`.
- Variables `DATALAKE_BUCKET = "urbanmove-datalake"` y `DEDUP_TABLE = "urbanmove-analytics-dedup"` (sin `AWS_ENDPOINT_URL` en AWS).
- `aws_lambda_event_source_mapping` desde `analytics-ingestion-queue` con `batch_size = 10` y `function_response_types = ["ReportBatchItemFailures"]`.

## Configuración

| Variable | Por defecto | Para qué |
|---|---|---|
| `DATALAKE_BUCKET` | (obligatoria) | Bucket S3 del Data Lake (`urbanmove-datalake`) |
| `DEDUP_TABLE` | (obligatoria) | Tabla DynamoDB de deduplicación (`urbanmove-analytics-dedup`) |
| `AWS_REGION` | `us-east-1` | Región AWS (la Lambda en AWS ya la inyecta automáticamente) |
| `AWS_ENDPOINT_URL` | (vacía) | Endpoint de LocalStack (`http://localstack:4566`); activa `forcePathStyle(true)` en S3 |
| `DEDUP_TTL_DAYS` | `30` | Días de retención de `PROCESSED#<eventId>` antes de expirar por TTL |
| `ATTEMPT_TIMEOUT_MS` | `2000` | Timeout por intento hacia S3/DynamoDB (máximo 3000) |
| `CALL_TIMEOUT_MS` | `3000` | Timeout total de llamada hacia S3/DynamoDB (máximo 3000, `AGENTS.md` 6.4) |
| `SAFETY_MARGIN_MS` | `15000` | Tiempo mínimo restante para procesar otro mensaje del lote |
