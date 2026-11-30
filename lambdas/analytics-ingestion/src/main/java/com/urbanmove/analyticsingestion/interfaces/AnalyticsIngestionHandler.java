package com.urbanmove.analyticsingestion.interfaces;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import com.urbanmove.analyticsingestion.application.IngestionOutcome;
import com.urbanmove.analyticsingestion.application.IngestionResult;
import com.urbanmove.analyticsingestion.application.RawMessage;
import com.urbanmove.analyticsingestion.application.StorageUnavailableException;
import com.urbanmove.analyticsingestion.infrastructure.LambdaComponents;
import com.urbanmove.analyticsingestion.infrastructure.LambdaConfig;
import com.urbanmove.analyticsingestion.infrastructure.logging.JsonLogEncoder;

/** Punto de entrada de la Lambda analytics-ingestion: procesa lotes SQS con ReportBatchItemFailures. */
public final class AnalyticsIngestionHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {
    private static final Logger log = LoggerFactory.getLogger(AnalyticsIngestionHandler.class);

    private static final class Shared {
        static final LambdaComponents INSTANCE = LambdaComponents.create(LambdaConfig.fromEnvironment(System.getenv()));
    }

    private final LambdaComponents components;

    public AnalyticsIngestionHandler() {
        this(Shared.INSTANCE);
    }

    public AnalyticsIngestionHandler(LambdaComponents components) {
        this.components = Objects.requireNonNull(components, "components");
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        if (event == null || event.getRecords() == null || event.getRecords().isEmpty()) {
            return new SQSBatchResponse(List.of());
        }

        List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            if (context.getRemainingTimeInMillis() < components.safetyMargin().toMillis()) {
                log.atWarn().addKeyValue("messageId", message.getMessageId())
                        .log("Not enough time left, the message goes back to the queue");
                failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
                continue;
            }
            if (!handle(message)) {
                failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
            }
        }
        return new SQSBatchResponse(failures);
    }

    private boolean handle(SQSEvent.SQSMessage message) {
        String previousCorrelationId = MDC.get(JsonLogEncoder.CORRELATION_ID);
        try {
            IngestionResult result = components.useCase().execute(
                    new RawMessage(message.getMessageId(), message.getBody()));
            if (result.correlationId() != null) {
                MDC.put(JsonLogEncoder.CORRELATION_ID, result.correlationId());
            } else {
                MDC.remove(JsonLogEncoder.CORRELATION_ID);
            }

            if (result.outcome() == IngestionOutcome.INGESTED
                    || result.outcome() == IngestionOutcome.DUPLICATE_IGNORED) {
                log.atInfo().addKeyValue("messageId", message.getMessageId())
                        .addKeyValue("outcome", result.outcome().name())
                        .log("Message processed");
                return true;
            }

            log.atError().addKeyValue("messageId", message.getMessageId())
                    .addKeyValue("outcome", result.outcome().name())
                    .addKeyValue("errors", result.errors())
                    .log("Message rejected and routed for DLQ");
            return false;
        } catch (StorageUnavailableException e) {
            log.atWarn().addKeyValue("messageId", message.getMessageId())
                    .log("Transient storage failure, SQS will retry: " + e.getMessage());
            return false;
        } catch (RuntimeException e) {
            log.atError().addKeyValue("messageId", message.getMessageId())
                    .setCause(e)
                    .log("Unexpected error processing message");
            return false;
        } finally {
            if (previousCorrelationId != null) {
                MDC.put(JsonLogEncoder.CORRELATION_ID, previousCorrelationId);
            } else {
                MDC.remove(JsonLogEncoder.CORRELATION_ID);
            }
        }
    }
}
