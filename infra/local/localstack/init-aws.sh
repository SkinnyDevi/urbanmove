#!/bin/bash
# Bus de eventos local (ADR-002), el mismo patrón que la práctica de mensajería:
#
#   productor ─► SNS urbanmove-domain-events ─┬─► SQS <consumidor>-queue ─► consumidor
#                                             │      (tras 3 fallos) ─► SQS <consumidor>-dlq
#                                             └─► ...
#
# Cada cola recibe SOLO los eventos que consume su servicio, gracias a un filtro por el atributo
# eventType del mensaje. La lista sale de la tabla del catálogo en docs/contracts/asyncapi/README.md.
#
# LocalStack lo ejecuta al arrancar (carpeta /etc/localstack/init/ready.d). En AWS lo crea Terraform.
set -euo pipefail

REGION=us-east-1
TOPIC_ARN=$(awslocal sns create-topic --name urbanmove-domain-events --region "$REGION" \
  --query TopicArn --output text)
echo "Tópico: $TOPIC_ARN"

# create_consumer <nombre> "<eventos separados por espacios>"   (lista vacía = todos los eventos)
create_consumer() {
  local name=$1 events=$2

  local dlq_url dlq_arn queue_url queue_arn
  dlq_url=$(awslocal sqs create-queue --queue-name "$name-dlq" --region "$REGION" --query QueueUrl --output text)
  dlq_arn=$(awslocal sqs get-queue-attributes --queue-url "$dlq_url" --attribute-names QueueArn \
    --region "$REGION" --query Attributes.QueueArn --output text)

  # Tras 3 recepciones sin éxito, el mensaje pasa a la DLQ (AGENTS.md 6.4).
  printf '{"RedrivePolicy":"{\\"deadLetterTargetArn\\":\\"%s\\",\\"maxReceiveCount\\":\\"3\\"}"}' "$dlq_arn" \
    > /tmp/queue-attributes.json
  queue_url=$(awslocal sqs create-queue --queue-name "$name-queue" --region "$REGION" \
    --attributes file:///tmp/queue-attributes.json --query QueueUrl --output text)
  queue_arn=$(awslocal sqs get-queue-attributes --queue-url "$queue_url" --attribute-names QueueArn \
    --region "$REGION" --query Attributes.QueueArn --output text)

  # RawMessageDelivery: la cola recibe el envelope tal cual, sin el sobre de SNS.
  if [ -z "$events" ]; then
    echo '{"RawMessageDelivery":"true"}' > /tmp/subscription.json
  else
    local list="" event
    for event in $events; do
      list="$list${list:+,}\\\"$event\\\""
    done
    printf '{"RawMessageDelivery":"true","FilterPolicy":"{\\"eventType\\":[%s]}"}' "$list" > /tmp/subscription.json
  fi
  awslocal sns subscribe --topic-arn "$TOPIC_ARN" --protocol sqs --notification-endpoint "$queue_arn" \
    --attributes file:///tmp/subscription.json --region "$REGION" > /dev/null
  echo "Cola $name-queue (+ $name-dlq): ${events:-todos los eventos}"
}

create_consumer availability "VehiclePurchased VehicleReserved ReservationCancelled ReservationExpired RideStarted RideFinished VehicleBatteryLow VehicleWithdrawnForMaintenance VehicleReturnedToService RelocationOrderCompleted VehicleRetired"
create_consumer history "VehiclePurchased VehicleReserved ReservationCancelled ReservationExpired RideStarted RideFinished VehicleBatteryLow VehicleWithdrawnForMaintenance VehicleReturnedToService RelocationOrderCreated RelocationOrderCompleted VehicleRetired"
create_consumer notifications "UserRegistered VehicleReserved ReservationCancelled ReservationExpired RideFinished VehicleWithdrawnForMaintenance DemandHotspotDetected RelocationOrderCreated RelocationOrderCompleted"
create_consumer telemetry "VehiclePurchased RideFinished RelocationOrderCompleted VehicleReturnedToService"
create_consumer inventory "VehiclePurchased VehicleWithdrawnForMaintenance VehicleReturnedToService"
create_consumer profiles "UserRegistered"
create_consumer reservations "RideStarted RideFinished"
create_consumer relocation "DemandHotspotDetected"
create_consumer maintenance-detection "VehicleBatteryLow"
create_consumer analytics-ingestion ""

echo "Bus de eventos listo"

# --- Data Lake S3 y tabla de deduplicación (bloque C) ---------------------------------------------
awslocal s3 mb s3://urbanmove-datalake --region "$REGION" > /dev/null
echo "Bucket S3 urbanmove-datalake creado"

awslocal dynamodb create-table \
  --table-name urbanmove-analytics-dedup \
  --billing-mode PAY_PER_REQUEST \
  --attribute-definitions AttributeName=pk,AttributeType=S \
  --key-schema AttributeName=pk,KeyType=HASH \
  --region "$REGION" > /dev/null
awslocal dynamodb update-time-to-live \
  --table-name urbanmove-analytics-dedup \
  --time-to-live-specification "Enabled=true,AttributeName=expiresAt" \
  --region "$REGION" > /dev/null
echo "Tabla DynamoDB urbanmove-analytics-dedup creada (con TTL en expiresAt)"

awslocal dynamodb create-table \
  --table-name urbanmove-analytics \
  --billing-mode PAY_PER_REQUEST \
  --attribute-definitions \
    AttributeName=pk,AttributeType=S \
    AttributeName=sk,AttributeType=S \
    AttributeName=gsi1pk,AttributeType=S \
    AttributeName=gsi1sk,AttributeType=S \
  --key-schema AttributeName=pk,KeyType=HASH AttributeName=sk,KeyType=RANGE \
  --global-secondary-indexes '[{"IndexName":"gsi1","KeySchema":[{"AttributeName":"gsi1pk","KeyType":"HASH"},{"AttributeName":"gsi1sk","KeyType":"RANGE"}],"Projection":{"ProjectionType":"ALL"}}]' \
  --region "$REGION" > /dev/null
awslocal dynamodb update-time-to-live \
  --table-name urbanmove-analytics \
  --time-to-live-specification "Enabled=true,AttributeName=expiresAt" \
  --region "$REGION" > /dev/null
echo "Tabla DynamoDB urbanmove-analytics creada (pk, sk, gsi1, TTL en expiresAt)"

# --- Lambda maintenance-detection (bloque B) ----------------------------------------------------
# VehicleBatteryLow -> maintenance-detection-queue -> Lambda -> POST /maintenance-orders.
# ReportBatchItemFailures: solo vuelven a la cola los mensajes que fallaron; tras 3 intentos, a la DLQ.
# Si algo falla aquí, el bus sigue funcionando: solo se avisa (ningún servicio depende de la Lambda).
deploy_maintenance_detection() {
  local jar=/opt/lambdas/maintenance-detection/maintenance-detection.jar
  if [ ! -f "$jar" ]; then
    echo "AVISO: no existe $jar (compila con: cd lambdas && mvn package). Lambda no desplegada."
    return 0
  fi
  printf '{"Variables":{"MAINTENANCE_URL":"http://maintenance:8080","JWT_SECRET":"%s"}}' "$JWT_SECRET" \
    > /tmp/maintenance-detection-env.json
  awslocal lambda create-function --function-name maintenance-detection --region "$REGION" \
    --runtime java25 --memory-size 256 --timeout 30 \
    --handler com.urbanmove.maintenancedetection.interfaces.MaintenanceDetectionHandler::handleRequest \
    --role arn:aws:iam::000000000000:role/LabRole \
    --environment file:///tmp/maintenance-detection-env.json \
    --zip-file "fileb://$jar" > /dev/null
  rm -f /tmp/maintenance-detection-env.json

  local queue_url queue_arn
  queue_url=$(awslocal sqs get-queue-url --queue-name maintenance-detection-queue --region "$REGION" \
    --query QueueUrl --output text)
  queue_arn=$(awslocal sqs get-queue-attributes --queue-url "$queue_url" --attribute-names QueueArn \
    --region "$REGION" --query Attributes.QueueArn --output text)
  awslocal lambda create-event-source-mapping --function-name maintenance-detection --region "$REGION" \
    --event-source-arn "$queue_arn" --batch-size 5 --function-response-types ReportBatchItemFailures > /dev/null
  echo "Lambda maintenance-detection conectada a maintenance-detection-queue"
}
deploy_maintenance_detection || echo "AVISO: no se pudo desplegar la Lambda maintenance-detection"

# --- Lambda analytics-ingestion (bloque C) ------------------------------------------------------
# Todos los eventos -> analytics-ingestion-queue -> Lambda -> S3 (raw/ -> trusted/ -> curated/) + DynamoDB dedup.
# ReportBatchItemFailures: solo vuelven a la cola los mensajes que fallaron; tras 3 intentos, a la DLQ.
deploy_analytics_ingestion() {
  local jar=/opt/lambdas/analytics-ingestion/analytics-ingestion.jar
  if [ ! -f "$jar" ]; then
    echo "AVISO: no existe $jar (compila con: cd lambdas && mvn package). Lambda no desplegada."
    return 0
  fi
  printf '{"Variables":{"DATALAKE_BUCKET":"urbanmove-datalake","DEDUP_TABLE":"urbanmove-analytics-dedup","AWS_ENDPOINT_URL":"http://localstack:4566"}}' \
    > /tmp/analytics-ingestion-env.json
  awslocal lambda create-function --function-name analytics-ingestion --region "$REGION" \
    --runtime java25 --memory-size 256 --timeout 30 \
    --handler com.urbanmove.analyticsingestion.interfaces.AnalyticsIngestionHandler::handleRequest \
    --role arn:aws:iam::000000000000:role/LabRole \
    --environment file:///tmp/analytics-ingestion-env.json \
    --zip-file "fileb://$jar" > /dev/null
  rm -f /tmp/analytics-ingestion-env.json

  local queue_url queue_arn
  queue_url=$(awslocal sqs get-queue-url --queue-name analytics-ingestion-queue --region "$REGION" \
    --query QueueUrl --output text)
  queue_arn=$(awslocal sqs get-queue-attributes --queue-url "$queue_url" --attribute-names QueueArn \
    --region "$REGION" --query Attributes.QueueArn --output text)
  awslocal lambda create-event-source-mapping --function-name analytics-ingestion --region "$REGION" \
    --event-source-arn "$queue_arn" --batch-size 10 --function-response-types ReportBatchItemFailures > /dev/null
  echo "Lambda analytics-ingestion conectada a analytics-ingestion-queue"
}
deploy_analytics_ingestion || echo "AVISO: no se pudo desplegar la Lambda analytics-ingestion"

# --- Lambda datamarts-builder (bloque C) --------------------------------------------------------
# EventBridge rate(5 minutes) / invocación manual -> Lambda -> S3 trusted/ -> curated/ + DynamoDB urbanmove-analytics.
DATAMARTS_BUILDER_DLQ_URL=$(awslocal sqs create-queue --queue-name datamarts-builder-dlq \
  --region "$REGION" --query QueueUrl --output text)
DATAMARTS_BUILDER_DLQ_ARN=$(awslocal sqs get-queue-attributes --queue-url "$DATAMARTS_BUILDER_DLQ_URL" \
  --attribute-names QueueArn --region "$REGION" --query Attributes.QueueArn --output text)
echo "Cola DLQ datamarts-builder-dlq creada ($DATAMARTS_BUILDER_DLQ_ARN)"

deploy_datamarts_builder() {
  local jar=/opt/lambdas/datamarts-builder/datamarts-builder.jar
  if [ ! -f "$jar" ]; then
    echo "AVISO: no existe $jar (compila con: cd lambdas && mvn package). Lambda no desplegada."
    return 0
  fi

  local fn_arn
  fn_arn=$(awslocal lambda create-function --function-name datamarts-builder --region "$REGION" \
    --runtime java25 --memory-size 256 --timeout 60 \
    --handler com.urbanmove.datamartsbuilder.infrastructure.config.DatamartsBuilderEntrypoint::handleRequest \
    --role arn:aws:iam::000000000000:role/LabRole \
    --environment '{"Variables":{"DATALAKE_BUCKET":"urbanmove-datalake","ANALYTICS_TABLE":"urbanmove-analytics","AWS_ENDPOINT_URL":"http://localstack:4566"}}' \
    --zip-file "fileb://$jar" --query FunctionArn --output text) || return 1
  if [ -z "$fn_arn" ] || [ "$fn_arn" = "None" ]; then
    echo "ERROR: create-function no devolvió FunctionArn para datamarts-builder" >&2
    return 1
  fi

  awslocal lambda wait function-active-v2 --function-name datamarts-builder --region "$REGION" || return 1

  local dest_cfg
  dest_cfg=$(python3 -c 'import json, sys; print(json.dumps({"OnFailure": {"Destination": sys.argv[1]}}))' \
    "$DATAMARTS_BUILDER_DLQ_ARN") || return 1
  awslocal lambda put-function-event-invoke-config --function-name datamarts-builder --region "$REGION" \
    --maximum-retry-attempts 2 \
    --maximum-event-age-in-seconds 240 \
    --destination-config "$dest_cfg" > /dev/null || return 1

  local rule_name=urbanmove-datamarts-builder-schedule
  local rule_arn
  rule_arn=$(awslocal events put-rule --name "$rule_name" --region "$REGION" \
    --schedule-expression "rate(5 minutes)" --state ENABLED --query RuleArn --output text) || return 1
  if [ -z "$rule_arn" ] || [ "$rule_arn" = "None" ]; then
    echo "ERROR: put-rule no devolvió RuleArn para $rule_name" >&2
    return 1
  fi

  awslocal lambda add-permission --function-name datamarts-builder --region "$REGION" \
    --statement-id eventbridge-datamarts-builder \
    --action lambda:InvokeFunction \
    --principal events.amazonaws.com \
    --source-arn "$rule_arn" > /dev/null || return 1

  python3 -c '
import json, sys
targets = [{
    "Id": "datamarts-builder-target",
    "Arn": sys.argv[1],
    "Input": json.dumps({"mode": "rebuild", "prefix": "trusted/"}),
    "DeadLetterConfig": {"Arn": sys.argv[2]},
}]
with open(sys.argv[3], "w", encoding="utf-8") as fh:
    json.dump(targets, fh)
' "$fn_arn" "$DATAMARTS_BUILDER_DLQ_ARN" /tmp/datamarts-builder-targets.json || return 1

  awslocal events put-targets --rule "$rule_name" --region "$REGION" \
    --targets file:///tmp/datamarts-builder-targets.json > /dev/null || return 1
  rm -f /tmp/datamarts-builder-targets.json

  echo "Lambda datamarts-builder desplegada y conectada a EventBridge ($rule_name -> rate(5 minutes))"
}
deploy_datamarts_builder || echo "AVISO: no se pudo desplegar la Lambda datamarts-builder"

# --- Lambda relocation-engine (bloque C) --------------------------------------------------------
# EventBridge rate(5 minutes) / invocación manual -> Lambda -> DynamoDB dm_demand -> SNS DemandHotspotDetected.
RELOCATION_ENGINE_DLQ_URL=$(awslocal sqs create-queue --queue-name relocation-engine-dlq \
  --region "$REGION" --query QueueUrl --output text)
RELOCATION_ENGINE_DLQ_ARN=$(awslocal sqs get-queue-attributes --queue-url "$RELOCATION_ENGINE_DLQ_URL" \
  --attribute-names QueueArn --region "$REGION" --query Attributes.QueueArn --output text)
echo "Cola DLQ relocation-engine-dlq creada ($RELOCATION_ENGINE_DLQ_ARN)"

deploy_relocation_engine() {
  local jar=/opt/lambdas/relocation-engine/relocation-engine.jar
  if [ ! -f "$jar" ]; then
    echo "AVISO: no existe $jar (compila con: cd lambdas && mvn package). Lambda no desplegada."
    return 0
  fi

  python3 -c '
import json, sys
payload = {
    "Variables": {
        "ANALYTICS_TABLE": "urbanmove-analytics",
        "EVENTS_TOPIC_ARN": sys.argv[1],
        "AWS_ENDPOINT_URL": "http://localstack:4566",
        "RELOCATION_STRATEGY": "THRESHOLD_RULE",
        "TARGET_AVAILABLE_VEHICLES": "7",
        "SURPLUS_RESERVE": "3",
    }
}
with open(sys.argv[2], "w", encoding="utf-8") as fh:
    json.dump(payload, fh)
' "$TOPIC_ARN" /tmp/relocation-engine-env.json || return 1

  local fn_arn
  fn_arn=$(awslocal lambda create-function --function-name relocation-engine --region "$REGION" \
    --runtime java25 --memory-size 256 --timeout 30 \
    --handler com.urbanmove.relocationengine.infrastructure.config.RelocationEngineEntrypoint::handleRequest \
    --role arn:aws:iam::000000000000:role/LabRole \
    --environment file:///tmp/relocation-engine-env.json \
    --zip-file "fileb://$jar" --query FunctionArn --output text) || {
    rm -f /tmp/relocation-engine-env.json
    return 1
  }
  rm -f /tmp/relocation-engine-env.json
  if [ -z "$fn_arn" ] || [ "$fn_arn" = "None" ]; then
    echo "ERROR: create-function no devolvió FunctionArn para relocation-engine" >&2
    return 1
  fi

  awslocal lambda wait function-active-v2 --function-name relocation-engine --region "$REGION" || return 1

  local dest_cfg
  dest_cfg=$(python3 -c 'import json, sys; print(json.dumps({"OnFailure": {"Destination": sys.argv[1]}}))' \
    "$RELOCATION_ENGINE_DLQ_ARN") || return 1
  awslocal lambda put-function-event-invoke-config --function-name relocation-engine --region "$REGION" \
    --maximum-retry-attempts 2 \
    --maximum-event-age-in-seconds 240 \
    --destination-config "$dest_cfg" > /dev/null || return 1

  local rule_name=urbanmove-relocation-engine-schedule
  local rule_arn
  rule_arn=$(awslocal events put-rule --name "$rule_name" --region "$REGION" \
    --schedule-expression "rate(5 minutes)" --state ENABLED --query RuleArn --output text) || return 1
  if [ -z "$rule_arn" ] || [ "$rule_arn" = "None" ]; then
    echo "ERROR: put-rule no devolvió RuleArn para $rule_name" >&2
    return 1
  fi

  awslocal lambda add-permission --function-name relocation-engine --region "$REGION" \
    --statement-id eventbridge-relocation-engine \
    --action lambda:InvokeFunction \
    --principal events.amazonaws.com \
    --source-arn "$rule_arn" > /dev/null || return 1

  python3 -c '
import json, sys
targets = [{
    "Id": "relocation-engine-target",
    "Arn": sys.argv[1],
    "DeadLetterConfig": {"Arn": sys.argv[2]},
}]
with open(sys.argv[3], "w", encoding="utf-8") as fh:
    json.dump(targets, fh)
' "$fn_arn" "$RELOCATION_ENGINE_DLQ_ARN" /tmp/relocation-engine-targets.json || return 1

  awslocal events put-targets --rule "$rule_name" --region "$REGION" \
    --targets file:///tmp/relocation-engine-targets.json > /dev/null || return 1
  rm -f /tmp/relocation-engine-targets.json

  echo "Lambda relocation-engine desplegada y conectada a EventBridge ($rule_name -> rate(5 minutes))"
}
deploy_relocation_engine || echo "AVISO: no se pudo desplegar la Lambda relocation-engine"

# --- Lambda reservation-expiration (bloque A) ---------------------------------------------------
# EventBridge rate(1 minute) -> Lambda -> POST /reservations/expirations (JWT svc-reservation-expiration).
# La regla se crea DISABLED y el bucle en segundo plano de este mismo init-aws.sh la activa en cuanto
# http://reservations:8080/health responde 200, garantizando que reservation-expiration-dlq permanezca
# vacía en un arranque normal.
RESERVATION_EXPIRATION_DLQ_URL=$(awslocal sqs create-queue --queue-name reservation-expiration-dlq \
  --region "$REGION" --query QueueUrl --output text)
RESERVATION_EXPIRATION_DLQ_ARN=$(awslocal sqs get-queue-attributes --queue-url "$RESERVATION_EXPIRATION_DLQ_URL" \
  --attribute-names QueueArn --region "$REGION" --query Attributes.QueueArn --output text)
echo "Cola DLQ reservation-expiration-dlq creada ($RESERVATION_EXPIRATION_DLQ_ARN)"

deploy_reservation_expiration() {
  local jar=/opt/lambdas/reservation-expiration/reservation-expiration.jar
  if [ ! -f "$jar" ]; then
    echo "AVISO: no existe $jar (compila con: cd lambdas && mvn package). Lambda no desplegada."
    return 0
  fi
  # Nota: al invocar esta función dentro de una lista `|| ...`, Bash desactiva `set -e` en su cuerpo;
  # por ello cada paso se comprueba explícitamente con `|| return 1`.
  python3 -c '
import json, os, sys
payload = {"Variables": {"RESERVATIONS_URL": "http://reservations:8080", "JWT_SECRET": os.environ["JWT_SECRET"]}}
with open(sys.argv[1], "w", encoding="utf-8") as fh:
    json.dump(payload, fh)
' /tmp/reservation-expiration-env.json || return 1

  local fn_arn
  fn_arn=$(awslocal lambda create-function --function-name reservation-expiration --region "$REGION" \
    --runtime java25 --memory-size 256 --timeout 30 \
    --handler com.urbanmove.reservationexpiration.infrastructure.config.ReservationExpirationHandler::handleRequest \
    --role arn:aws:iam::000000000000:role/LabRole \
    --environment file:///tmp/reservation-expiration-env.json \
    --zip-file "fileb://$jar" --query FunctionArn --output text) || {
    rm -f /tmp/reservation-expiration-env.json
    return 1
  }
  rm -f /tmp/reservation-expiration-env.json
  if [ -z "$fn_arn" ] || [ "$fn_arn" = "None" ]; then
    echo "ERROR: create-function no devolvió FunctionArn para reservation-expiration" >&2
    return 1
  fi

  awslocal lambda wait function-active-v2 --function-name reservation-expiration --region "$REGION" || return 1

  # Fallos de ejecución: AWS Lambda reintenta 2 veces y envía el sobre de fallo a reservation-expiration-dlq.
  local dest_cfg
  dest_cfg=$(python3 -c 'import json, sys; print(json.dumps({"OnFailure": {"Destination": sys.argv[1]}}))' \
    "$RESERVATION_EXPIRATION_DLQ_ARN") || return 1
  awslocal lambda put-function-event-invoke-config --function-name reservation-expiration --region "$REGION" \
    --maximum-retry-attempts 2 \
    --maximum-event-age-in-seconds 240 \
    --destination-config "$dest_cfg" > /dev/null || return 1

  local rule_name=urbanmove-reservation-expiration-schedule
  local rule_arn
  python3 -c '
import json, sys
targets = [{"Id": "reservation-expiration-target", "Arn": sys.argv[1], "DeadLetterConfig": {"Arn": sys.argv[2]}}]
with open(sys.argv[3], "w", encoding="utf-8") as fh:
    json.dump(targets, fh)
' "$fn_arn" "$RESERVATION_EXPIRATION_DLQ_ARN" /tmp/reservation-expiration-targets.json || return 1

  rule_arn=$(awslocal events put-rule --name "$rule_name" --region "$REGION" \
    --schedule-expression "rate(1 minute)" --state DISABLED --query RuleArn --output text) || return 1
  if [ -z "$rule_arn" ] || [ "$rule_arn" = "None" ]; then
    echo "ERROR: put-rule no devolvió RuleArn para $rule_name" >&2
    return 1
  fi

  awslocal lambda add-permission --function-name reservation-expiration --region "$REGION" \
    --statement-id eventbridge-reservation-expiration \
    --action lambda:InvokeFunction \
    --principal events.amazonaws.com \
    --source-arn "$rule_arn" > /dev/null || return 1

  awslocal events put-targets --rule "$rule_name" --region "$REGION" \
    --targets file:///tmp/reservation-expiration-targets.json > /dev/null || return 1

  # En LocalStack 4.14.0, EnableRule solo cambia el metadato sin registrar el job en el planificador:
  # el job se registra al llamar a put-targets sobre una regla ENABLED. Esperamos en segundo plano
  # a que reservations responda 200 en /health para activar la regla y registrar el target sin
  # disparos fallidos en el arranque (reservation-expiration-dlq queda vacía).
  nohup bash -c '
    for _ in $(seq 1 150); do
      if curl -sf --max-time 2 http://reservations:8080/health > /dev/null 2>&1; then
        awslocal events put-rule --name "'"$rule_name"'" --region "'"$REGION"'" \
          --schedule-expression "rate(1 minute)" --state ENABLED > /dev/null &&
        awslocal events put-targets --rule "'"$rule_name"'" --region "'"$REGION"'" \
          --targets file:///tmp/reservation-expiration-targets.json > /dev/null &&
        echo "Regla '"$rule_name"' activada tras /health 200 de reservations" &&
        exit 0
        echo "ERROR: fallo al activar la regla '"$rule_name"'" >&2
        exit 1
      fi
      sleep 2
    done
    echo "AVISO: reservations no respondió /health en 300 s; regla '"$rule_name"' sigue DISABLED"
  ' > /tmp/activate-reservation-expiration.log 2>&1 < /dev/null &

  echo "Lambda reservation-expiration desplegada (regla $rule_name en estado DISABLED hasta que reservations esté healthy)"
}
deploy_reservation_expiration || echo "AVISO: no se pudo desplegar la Lambda reservation-expiration"
