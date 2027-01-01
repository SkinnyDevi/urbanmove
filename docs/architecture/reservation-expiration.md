# Expiración automática de reservas (Lambda `reservation-expiration`)

Bloque A. Código en [`lambdas/reservation-expiration/`](../../lambdas/reservation-expiration).

Las reservas de vehículos caducan a los 15 minutos (`RESERVATION_TTL_MINUTES = 15`). Aunque `reservations` aplica expiración perezosa en lecturas y comandos, las reservas vencidas que no reciben tráfico seguirían bloqueando la disponibilidad del vehículo y sin emitir `ReservationExpired`. Esta Lambda se dispara cada minuto desde EventBridge y solicita a `reservations` el barrido por lotes (`POST /reservations/expirations`), sin acceder nunca a DynamoDB ([ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md), [ADR-007](../adr/ADR-007-reservas-sin-doble-reserva.md) D3).

* **Contrato REST consumido:** `POST /reservations/expirations` (`expireReservations`) en [`docs/contracts/openapi/reservations.yaml`](../contracts/openapi/reservations.yaml).
* **Arquitectura hexagonal de referencia:** [ADR-008](../adr/ADR-008-estructura-hexagonal-de-referencia.md) (`architecture/{model, ports, usecases}` + `infrastructure/{in, out, http, security, logging, config}`, verificada por `ArchitectureBoundariesTest` sin excepciones).
* **Documento hermano:** [`docs/architecture/reservations-rides.md`](reservations-rides.md) (§1.5, §3.5, §4 y §5.3).

---

## 1. Flujo de ejecución

```mermaid
sequenceDiagram
    participant EB as EventBridge rate(1 minute)
    participant LAMSVC as AWS Lambda (invocación asíncrona + event_invoke_config)
    participant H as ReservationExpirationHandler / ExpirationEventAdapter
    participant UC as RunExpirationSweepUseCase
    participant HTTP as HttpReservationsExpirationClient
    participant RES as reservations (:8093)
    participant DLQ as SQS reservation-expiration-dlq

    EB->>LAMSVC: Entrega asíncrona ScheduledEvent (cada 1 min)
    alt Fallo de entrega de EventBridge (permisos / throttling)
        EB->>DLQ: Target DeadLetterConfig
    else Entrega aceptada por AWS Lambda
        LAMSVC->>H: handleRequest(ScheduledEvent, Context)
        Note over H: Genera batchCorrelationId (UUID) y lo coloca en MDC (limpieza en finally)
        H->>UC: execute(batchCorrelationId, maxBatchSize, remainingTimeMillis)
        loop Mientras hasMore == true y quede margen de tiempo
            alt remainingTimeMillis <= safetyMargin
                UC-->>H: StoppedEarly(SAFETY_MARGIN_REACHED)
                H-->>LAMSVC: 200 OK (WARN, status=STOPPED_EARLY; siguiente minuto continúa)
            else Margen suficiente
                UC->>HTTP: expireBatch(batchCorrelationId, maxBatchSize)
                Note over HTTP: Firma JWT HS256 fresco (svc-reservation-expiration, admin, 60 s)
                HTTP->>RES: POST /reservations/expirations {maxBatchSize} [JWT, X-Correlation-Id, timeout <= 3 s]
                alt 200 OK (ExpirationBatchResult válido)
                    RES-->>HTTP: {expiredCount, reservationIds, hasMore, processedAt}
                    HTTP-->>UC: Succeeded(batch, attempts)
                    alt hasMore == false
                        UC-->>H: Completed(summary)
                        H-->>LAMSVC: 200 OK (INFO, status=COMPLETED)
                    else hasMore == true y expiredCount == 0 (guarda M4)
                        UC-->>H: StoppedEarly(ZERO_PROGRESS_WITH_HAS_MORE)
                        H-->>LAMSVC: 200 OK (ERROR alert=EXPIRATION_ZERO_PROGRESS, status=STOPPED_EARLY; evita bucle infinito)
                    else hasMore == true y expiredCount > 0
                        Note over UC: Continúa al siguiente lote
                    end
                else 5xx, 429, timeout o error de red
                    HTTP->>RES: Reintento con backoff exponencial + jitter (RetryPolicy, máx. 3 intentos)
                    opt Intentos agotados
                        HTTP-->>UC: Failed(attempts, reason, cause)
                        UC-->>H: Result.Failed(...)
                        H-->>LAMSVC: Lanza ExpirationSweepFailedException (log ERROR)
                        Note over LAMSVC,DLQ: AWS Lambda reintenta (maximum_retry_attempts = 2)
                        LAMSVC->>DLQ: Destino on_failure envía payload con condition=RetriesExhausted
                    end
                else 401, 403, 4xx o JSON 200 inválido
                    HTTP-->>UC: Failed(attempt=1, sin reintento)
                    UC-->>H: Result.Failed(...)
                    H-->>LAMSVC: Lanza ExpirationSweepFailedException (log ERROR)
                    LAMSVC->>DLQ: Tras agotar reintentos asíncronos de Lambda
                end
            end
        end
    end
```

---

## 2. Decisiones de diseño

| Tema | Decisión | Motivo |
|---|---|---|
| Propiedad de datos y eventos | La Lambda solo invoca `POST /reservations/expirations`; es `reservations` quien modifica DynamoDB y publica `ReservationExpired` con el `originCorrelationId` de cada reserva. | Respeta el aislamiento de base de datos ([ADR-001](../adr/ADR-001-base-de-datos-por-servicio.md)) y el `source` oficial `urbanmove.reservations` del catálogo AsyncAPI (D3). |
| Arquitectura hexagonal (ADR-008) | `ReservationExpirationHandler` vive en `infrastructure/config/` (mismo papel que `<Servicio>Application`), aloja `Shared.INSTANCE` y delega en el adaptador primario puro `infrastructure/in/lambda/ExpirationEventAdapter`. El puerto `ReservationsExpirationClient` no expone ni HTTP ni JWT. | Cumple la regla D1 de ADR-008 con cero excepciones en `ArchitectureBoundariesTest` y mantiene `architecture/` 100 % libre de librerías externas. |
| Autenticación de servicio | `ServiceTokenIssuer` firma un JWT HS256 fresco en cada petición (`sub = svc-reservation-expiration`, `roles = [admin]`, validez de **60 s**) validando `JWT_SECRET` con `JwtSecretPolicy` (≥ 32 caracteres y ≥ 32 bytes UTF-8). `reservations` acepta `Caller.Service` **exclusivamente** en `POST /reservations/expirations` y rechaza con `403` el resto de endpoints (`GET /reservations`, `GET /reservations/{id}`, `/hold`, creación y cancelación). | Coherente con D1 (`docs/plan-bloque-a.md`) y `reservations.yaml`, acotando al mínimo tanto la ventana temporal como la superficie autorizada del token de servicio (mitigación de R2-A1; evolución de `aud` propuesta en [ADR-009](../adr/ADR-009-audiencias-jwt.md)). Nunca se reutiliza un token caducado entre invocaciones en caliente ni se registra el secreto en logs o `toString()`. |
| Margen de seguridad (`safetyMargin`) | Antes de cada lote, `RunExpirationSweepUseCase` comprueba `remainingTimeMillis <= safetyMargin` (15 s por defecto). Si no queda margen, devuelve `StoppedEarly(SAFETY_MARGIN_REACHED)`, registra `WARN` y termina **con éxito**. | Evita cortes abruptos por timeout de Lambda y falsos envíos a DLQ cuando hay picos de reservas vencidas; la ejecución del minuto siguiente continúa desde donde quedó. |
| Guarda de progreso cero (M4) | Si `reservations` responde `200 OK` con `hasMore: true` y `expiredCount: 0`, el caso de uso devuelve `StoppedEarly(ZERO_PROGRESS_WITH_HAS_MORE)`, registra **`ERROR`** con campo estructurado `alert=EXPIRATION_ZERO_PROGRESS` y termina sin reintentar el bucle. | Impide bucles sin progreso hasta agotar el timeout y permite disparar alertas automáticas si la cabeza de `gsi1` queda bloqueada. |
| Reintentos y DLQ | Reintentos transitorios acotados dentro de la invocación (`RetryPolicy`: máx. 3 intentos, timeout ≤ 3 s, *backoff* exponencial + *jitter*). Si falla el barrido, el adaptador lanza `ExpirationSweepFailedException` para que el **servicio AWS Lambda** reintente (`maximum_retry_attempts = 2`) y envíe el evento fallido a `reservation-expiration-dlq` mediante `destination_config.on_failure`. | El `DeadLetterConfig` del target de EventBridge solo captura fallos de entrega previos a la invocación; el destino `on_failure` de `event_invoke_config` garantiza que los fallos de ejecución lleguen a la DLQ (D3). |
| Reutilización de conexiones | `LambdaComponents` (`ObjectMapper`, `HttpClient`, `ServiceTokenIssuer`, `RetryPolicy`, adaptadores y caso de uso) se crea una única vez por contenedor en `ReservationExpirationHandler.Shared.INSTANCE`. | Reutilización segura en *warm start* (`AGENTS.md` §5.1) sin almacenar ningún estado mutable de negocio en memoria. |

---

## 3. Comportamiento ante fallos

| Escenario | Reintento HTTP interno (`RetryPolicy`) | Respuesta de la Lambda | Nivel de log | Destino final / recuperación |
|---|---|---|---|---|
| `200 OK` con `hasMore: false` | No aplica | Éxito (`status: "COMPLETED"`) | `INFO` | Fin del barrido; siguiente disparo en 1 min. |
| `200 OK` con `hasMore: true` y `remainingTime <= safetyMargin` | No aplica | Éxito (`status: "STOPPED_EARLY"`, `stopReason: "SAFETY_MARGIN_REACHED"`) | `WARN` | No va a DLQ; la siguiente invocación programada continúa. |
| `200 OK` con `hasMore: true` y `expiredCount == 0` (M4) | No aplica | Éxito (`status: "STOPPED_EARLY"`, `stopReason: "ZERO_PROGRESS_WITH_HAS_MORE"`) | **`ERROR`** (`alert=EXPIRATION_ZERO_PROGRESS`) | Detiene el bucle sin agotar el timeout y alerta a operaciones; investigar logs de `reservations` (`BrokenHoldInvariant` / `BROKEN_HOLDS`). |
| `5xx`, `429`, `408`, timeout total de petición/cuerpo (`HttpTimeoutException` vía `sendAsync().get(timeout)`, que al vencer cancela la petición y cierra la conexión) o fallo de red (`IOException`) | Sí, hasta `MAX_ATTEMPTS` (3) con *backoff* exponencial + *jitter* | Si se recupera: éxito. Si agota intentos: lanza `ExpirationSweepFailedException` | `WARN` por intento; `ERROR` al agotar | AWS Lambda reintenta 2 veces más; si persiste, envía payload con `condition: "RetriesExhausted"` a `reservation-expiration-dlq`. |
| `401` o `403` (secreto JWT erróneo o rol rechazado) | **No** (fallo inmediato en intento 1) | Lanza `ExpirationSweepFailedException` | `ERROR` | AWS Lambda reintenta 2 veces y envía a `reservation-expiration-dlq`. Corregir `JWT_SECRET`. |
| Otros `4xx` (`400`, `404`) o cuerpo `200` mal formado | **No** (fallo inmediato en intento 1) | Lanza `ExpirationSweepFailedException` | `ERROR` | AWS Lambda reintenta 2 veces y envía a `reservation-expiration-dlq`. Revisar contrato/URL. |
| Fallo de entrega desde EventBridge (permisos o *throttling*) | No aplica (no invoca el handler) | — | — | `DeadLetterConfig` del target de EventBridge envía el evento a `reservation-expiration-dlq`. |

---

## 4. Validación en LocalStack 4.14.0

Experimento realizado sobre `localstack/localstack:4.14.0` para confirmar el comportamiento real de EventBridge y la invocación asíncrona de Lambda en el entorno local:

1. **Regla programada EventBridge `rate(1 minute)` → Lambda:** funciona de forma nativa en LocalStack 4.14.0, disparando la función aproximadamente cada `60 s` con el payload estándar `Scheduled Event`.
2. **Reintentos asíncronos y destino `on_failure` a DLQ (`put-function-event-invoke-config`):** con `--maximum-retry-attempts 2` y `--destination-config '{"OnFailure":{"Destination":"<dlq-arn>"}}'`, LocalStack reproduce fielmente la cadencia de AWS:
   - intento inicial en `t = 0 s`;
   - reintento 1 en `t ≈ 60 s`;
   - reintento 2 en `t ≈ 180 s`;
   - entrega del sobre de fallo en `reservation-expiration-dlq` en `t ≈ 192 s` con `"condition": "RetriesExhausted"` y `"approximateInvokeCount": 3`.
3. **Diferencia de CLI entre LocalStack y AWS:** dentro del contenedor de LocalStack 4.14.0, `awslocal` utiliza AWS CLI v1 (acepta `--payload '{...}'` directamente y falla si se pasa `--cli-binary-format raw-in-base64-out`), mientras que en AWS con AWS CLI v2 **sí** es obligatorio incluir `--cli-binary-format raw-in-base64-out`.
4. **Activación diferida en LocalStack 4.14.0 (`EnableRule` vs `PutRule` + `PutTargets`):** en el proveedor de EventBridge de LocalStack 4.14.0, `EnableRule` únicamente cambia el metadato `State` a `ENABLED` sin registrar el *job* periódico en el planificador; el *job* solo se registra al invocar `put-targets` sobre una regla en estado `ENABLED`. Por ello, `init-aws.sh` crea la regla inicialmente en `DISABLED` y lanza en segundo plano una espera sobre `http://reservations:8080/health` que, al recibir `200`, ejecuta `put-rule --state ENABLED` seguido de `put-targets`. Así se evita cualquier disparo fallido antes de que `reservations` esté sano y `reservation-expiration-dlq` permanece vacía en todo arranque normal.

---

## 5. Reprocesar `reservation-expiration-dlq` (escenario de fallo 2)

A diferencia de una cola de eventos de negocio, los mensajes de `reservation-expiration-dlq` representan disparos periódicos (`ScheduledEvent`) que fallaron (por ejemplo, mientras `reservations` estuvo caído o con un `JWT_SECRET` desalineado). Como `POST /reservations/expirations` es naturalmente idempotente y barre **todas** las reservas `ACTIVE` vencidas (`holdExpiresAt <= now`), no es necesario reinyectar cada disparo perdido uno por uno: basta con ejecutar un único barrido tras restaurar el servicio.

1. **Inspeccionar la DLQ y los logs** para identificar la causa raíz (`batchCorrelationId` y `reason`):
   ```bash
   # Local (LocalStack)
   docker compose exec localstack awslocal logs filter-log-events \
     --log-group-name /aws/lambda/reservation-expiration

   docker compose exec localstack awslocal sqs receive-message \
     --queue-url http://localhost:4566/000000000000/reservation-expiration-dlq \
     --max-number-of-messages 5
   ```
2. **Corregir la causa raíz** (`reservations` sano en `GET /health`, `RESERVATIONS_URL`, `JWT_SECRET` o permisos) y verificar `200 UP`.
3. **Disparar el barrido de recuperación** (o esperar al siguiente tick de `rate(1 minute)`):
   ```bash
   # Local (LocalStack 4.14.0: awslocal usa AWS CLI v1, sin --cli-binary-format)
   docker compose exec localstack awslocal lambda invoke \
     --function-name reservation-expiration \
     --payload '{"source":"aws.events","detail-type":"Scheduled Event","detail":{}}' \
     /tmp/expiration-response.json

   # AWS (AWS CLI v2 requiere --cli-binary-format raw-in-base64-out)
   aws lambda invoke \
     --function-name reservation-expiration \
     --cli-binary-format raw-in-base64-out \
     --payload '{"source":"aws.events","detail-type":"Scheduled Event","detail":{}}' \
     /tmp/expiration-response.json
   ```
4. **Confirmar `status: "COMPLETED"` y `hasMore: false`** en `/tmp/expiration-response.json`, y purgar los mensajes ya atendidos de `reservation-expiration-dlq`:
   ```bash
   # Local (LocalStack)
   docker compose exec localstack awslocal sqs purge-queue \
     --queue-url http://localhost:4566/000000000000/reservation-expiration-dlq

   # AWS (sustituir <cuenta>)
   aws sqs purge-queue \
     --queue-url https://sqs.us-east-1.amazonaws.com/<cuenta>/reservation-expiration-dlq
   ```

---

## 6. Configuración

| Variable | Obligatoria | Por defecto | Descripción |
|---|---|---|---|
| `RESERVATIONS_URL` | Sí | — | URL base HTTP(S) absoluta del servicio `reservations` (p. ej. `http://reservations:8080`). |
| `JWT_SECRET` | Sí | — | Secreto HS256 (mínimo 32 caracteres y 32 bytes UTF-8, validado por `JwtSecretPolicy`). Nunca se escribe en código ni logs. |
| `HTTP_TIMEOUT_MS` | No | `3000` | Timeout por intento HTTP en ms (`1..3000`, `AGENTS.md` §6.4). |
| `MAX_ATTEMPTS` | No | `3` | Número máximo de intentos HTTP por lote (`1..5`). |
| `MAX_BATCH_SIZE` | No | `50` | Límite `maxBatchSize` enviado a `POST /reservations/expirations` (`1..200`). |
| `SAFETY_MARGIN_MS` | No | `15000` | Margen mínimo de tiempo restante en ms para iniciar un nuevo lote (`> maxAttempts × httpTimeout + Σ esperas máximas` de `RetryPolicy`; `9600 ms` por defecto). |

---

## 7. Despliegue en local y recursos Terraform (tarea A-17)

### Local (`docker-compose.yml` + `infra/local/localstack/init-aws.sh`)
- El servicio `lambda-build` compila `lambdas/reservation-expiration/target/reservation-expiration.jar` y lo monta en el contenedor de `localstack`.
- `init-aws.sh` crea la cola `reservation-expiration-dlq`, despliega la función (`runtime = java25`, `memory-size = 256`, `timeout = 30`, `role = arn:aws:iam::000000000000:role/LabRole`), configura `put-function-event-invoke-config --maximum-retry-attempts 2 --destination-config '{"OnFailure":{"Destination":"<dlq-arn>"}}'`, crea la regla `events put-rule --schedule-expression "rate(1 minute)"` en estado **`DISABLED`**, añade `lambda add-permission` para EventBridge y registra el target con `DeadLetterConfig`.
- Para garantizar que `reservation-expiration-dlq` permanezca **vacía en un arranque normal** aunque `reservations` tarde en compilar o arrancar, `init-aws.sh` espera en segundo plano a que `http://reservations:8080/health` responda `200` y entonces ejecuta `put-rule --state ENABLED` + `put-targets` (requisito de LocalStack 4.14.0 para registrar el *job* en el planificador, ver §4). Así no se produce ningún disparo fallido antes de que `reservations` esté operativo y `docker compose up -d --wait` termina limpio sin contenedores efímeros adicionales.

### Recursos Terraform requeridos para AWS Academy (A-17)
Cumpliendo estrictamente `AGENTS.md` §8 (**exclusivamente `data.aws_iam_role.lab_role.arn`**, **prohibido crear `aws_iam_role`**, **sin NAT Gateways ni EIPs** y tamaño mínimo):

> **Requisito previo en AWS Academy:** comprobar antes del despliegue que `LabRole` permite crear, describir y eliminar interfaces de red elásticas (`ec2:CreateNetworkInterface`, `ec2:DescribeNetworkInterfaces`, `ec2:DeleteNetworkInterface`) para adjuntar la Lambda a la VPC (`vpc_config`).

1. **`data "aws_iam_role" "lab_role"`**: consulta el rol preexistente `LabRole` (`name = "LabRole"`).
2. **`aws_sqs_queue.reservation_expiration_dlq`**: cola `reservation-expiration-dlq` (retención estándar de 4 días, `345600 s`).
   - Nota operativa de observabilidad: con `maximum_retry_attempts = 2`, AWS Lambda reintenta ~60 s tras el primer fallo y ~120 s tras el segundo (~192 s en total contando ejecución + reintentos) antes de depositar el sobre de fallo en `reservation-expiration-dlq`; por ello una comprobación inmediata puede no reflejar todavía un fallo ocurrido en los últimos ~192 s.
3. **`aws_sqs_queue_policy.reservation_expiration_dlq_eventbridge`**: política sobre `reservation-expiration-dlq` que autoriza a `events.amazonaws.com` la acción `sqs:SendMessage` condicionada a `aws:SourceArn = aws_cloudwatch_event_rule.reservation_expiration_schedule.arn` (requerida para el `dead_letter_config` del target de EventBridge).
4. **`aws_cloudwatch_log_group.reservation_expiration`**: `/aws/lambda/reservation-expiration` creado **de antemano** con retención acotada (`7` días para contener costes en AWS Academy).
5. **`aws_security_group.reservation_expiration_lambda`**: Security Group propio para la Lambda dentro de la VPC, con egress restringido exclusivamente al Security Group del servicio `reservations` en el puerto `8080` (y sin exponer `/reservations/expirations` a Internet).
6. **`aws_lambda_function.reservation_expiration`**:
   - `function_name = "reservation-expiration"`
   - `role = data.aws_iam_role.lab_role.arn`
   - `runtime = "java25"`
   - `handler = "com.urbanmove.reservationexpiration.infrastructure.config.ReservationExpirationHandler::handleRequest"`
   - `filename = ".../lambdas/reservation-expiration/target/reservation-expiration.jar"` + `source_code_hash = filebase64sha256(...)`
   - `memory_size = 256`, `timeout = 30`
   - `vpc_config { subnet_ids = [...], security_group_ids = [aws_security_group.reservation_expiration_lambda.id] }` (dentro de la VPC, **sin NAT Gateway**; la Lambda solo hace llamadas internas a `reservations` dentro de la VPC).
   - `depends_on = [aws_cloudwatch_log_group.reservation_expiration]` (garantiza que la retención de 7 días ya existe antes del primer log).
   - `environment.variables`: `RESERVATIONS_URL` apuntando a una **URL interna estable** resuelta por AWS Cloud Map (`http://reservations.urbanmove.local:8080`) o un ALB interno (`internal = true`), `JWT_SECRET` (inyectado mediante variable sensible de Terraform, nunca en el repositorio), `HTTP_TIMEOUT_MS = "3000"`, `MAX_ATTEMPTS = "3"`, `MAX_BATCH_SIZE = "50"`, `SAFETY_MARGIN_MS = "15000"`.
7. **`aws_lambda_function_event_invoke_config.reservation_expiration`**:
   - `function_name = aws_lambda_function.reservation_expiration.function_name`
   - `maximum_retry_attempts = 2`
   - `maximum_event_age_in_seconds = 240` (acotado a pocos minutos: con disparo cada 60 s evita acumular eventos obsoletos)
   - `destination_config { on_failure { destination = aws_sqs_queue.reservation_expiration_dlq.arn } }`
8. **`aws_cloudwatch_event_rule.reservation_expiration_schedule`**:
   - `name = "urbanmove-reservation-expiration-schedule"`
   - `schedule_expression = "rate(1 minute)"`
9. **`aws_cloudwatch_event_target.reservation_expiration`**:
   - `rule = aws_cloudwatch_event_rule.reservation_expiration_schedule.name`
   - `arn = aws_lambda_function.reservation_expiration.arn`
   - `dead_letter_config { arn = aws_sqs_queue.reservation_expiration_dlq.arn }` (fallos de entrega de EventBridge)
10. **`aws_lambda_permission.allow_eventbridge_reservation_expiration`**:
    - `action = "lambda:InvokeFunction"`, `principal = "events.amazonaws.com"`, `source_arn = aws_cloudwatch_event_rule.reservation_expiration_schedule.arn`.
