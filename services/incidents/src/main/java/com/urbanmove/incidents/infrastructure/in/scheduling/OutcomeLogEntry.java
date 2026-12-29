package com.urbanmove.incidents.infrastructure.in.scheduling;

import com.urbanmove.incidents.architecture.model.relay.MaintenanceRelay.DeliveryResult;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.infrastructure.logging.CorrelationScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;

/** Línea de log de un relé procesado; su correlationId va en el MDC, como en el resto de los logs. */
record OutcomeLogEntry(RelayOutcome outcome) {

    private static final Logger log = LoggerFactory.getLogger(OutcomeLogEntry.class);
    private static final String ERROR = "error";
    private static final String ORDER_ID = "maintenanceOrderId";

    void write() {
        try (CorrelationScope ignored = CorrelationScope.open(outcome.correlationId())) {
            writeOutcome();
        }
    }

    private void writeOutcome() {
        switch (outcome) {
            case RelayOutcome.Linked linked -> at(Level.INFO, linked.attempts())
                    .addKeyValue(ORDER_ID, linked.orderId().value())
                    .log("Maintenance order linked");
            case RelayOutcome.WillRetry retry -> at(Level.WARN, retry.attempts())
                    .addKeyValue(ERROR, retry.error().text())
                    .addKeyValue("retryAt", retry.retryAt())
                    .log("Maintenance relay failed and will be retried");
            case RelayOutcome.Failed failed -> at(Level.ERROR, failed.attempts())
                    .addKeyValue(ERROR, failed.error().text())
                    .log("Maintenance relay stopped until an administrator retries it");
            case RelayOutcome.Superseded late -> withResult(at(Level.WARN, late.attempts()), late.result())
                    .log("Maintenance relay result ignored because its attempt is no longer current");
            case RelayOutcome.NotRecorded lost -> withResult(at(Level.WARN, lost.attempts()), lost.result())
                    .log("Maintenance relay result not stored; it will be sent again with the same key");
            case RelayOutcome.Skipped ignored ->
                    at(Level.DEBUG).log("Maintenance relay skipped because another process handled it");
        }
    }

    private LoggingEventBuilder at(Level level, int attempts) {
        return at(level).addKeyValue("attempts", attempts);
    }

    private LoggingEventBuilder at(Level level) {
        return log.atLevel(level).addKeyValue("incidentId", outcome.incidentId().value());
    }

    private static LoggingEventBuilder withResult(LoggingEventBuilder entry, DeliveryResult result) {
        return switch (result) {
            case DeliveryResult.OrderObtained(var orderId) -> entry.addKeyValue(ORDER_ID, orderId.value());
            case DeliveryResult.TransientFailure(var error) -> entry.addKeyValue(ERROR, error.text());
            case DeliveryResult.PermanentFailure(var error) -> entry.addKeyValue(ERROR, error.text());
        };
    }
}
