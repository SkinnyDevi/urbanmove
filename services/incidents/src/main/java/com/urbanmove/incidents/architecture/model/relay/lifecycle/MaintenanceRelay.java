package com.urbanmove.incidents.architecture.model.relay.lifecycle;

import com.urbanmove.incidents.architecture.model.relay.DeliveryResult;
import com.urbanmove.incidents.architecture.model.relay.MaintenanceOrderId;
import com.urbanmove.incidents.architecture.model.relay.RelayError;
import java.time.Instant;
import java.util.Optional;

/** Estado del envío de una incidencia a `maintenance`. */
public sealed interface MaintenanceRelay
        permits NotApplicable, Pending, Linked, Failed {

    /** Intentos del ciclo actual. */
    int attempts();

    Optional<RelayError> recordedError();

    /** Relé que queda al cerrar la incidencia: solo se cancela el que nunca se ha enviado. */
    default MaintenanceRelay afterClosing() {
        return this;
    }

    /** Aplica el resultado de `sent`; si ya no es el intento vigente, un fallo se ignora y una orden se enlaza. */
    default MaintenanceRelay settle(Sending sent, DeliveryResult result, Instant now, RetryPolicy policy) {
        return switch (result) {
            case DeliveryResult.OrderObtained(MaintenanceOrderId orderId) -> linkTo(orderId);
            case DeliveryResult.TransientFailure(RelayError error) ->
                    sent.equals(this) ? sent.retryLater(error, now, policy) : this;
            case DeliveryResult.PermanentFailure(RelayError error) ->
                    sent.equals(this) ? new Failed(sent.attempt(), error) : this;
        };
    }

    default MaintenanceRelay linkTo(MaintenanceOrderId orderId) {
        return new Linked(orderId, attempts());
    }
}
