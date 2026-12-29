package com.urbanmove.incidents.architecture.model.relay;

import com.urbanmove.incidents.architecture.model.relay.Pending.Relaunched;
import com.urbanmove.incidents.architecture.model.relay.Pending.Sending;
import java.time.Instant;
import java.util.Optional;

/** Estado del envío de una incidencia a `maintenance`. */
public sealed interface MaintenanceRelay
        permits MaintenanceRelay.NotApplicable, Pending, MaintenanceRelay.Linked, MaintenanceRelay.Failed {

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

    /** No hay orden que abrir: el tipo no la necesita o la incidencia se cerró antes del primer envío. */
    record NotApplicable() implements MaintenanceRelay {

        @Override
        public int attempts() {
            return 0;
        }

        @Override
        public Optional<RelayError> recordedError() {
            return Optional.empty();
        }

        @Override
        public MaintenanceRelay linkTo(MaintenanceOrderId orderId) {
            return this;
        }
    }

    /** Orden de `maintenance` enlazada (terminal). */
    record Linked(MaintenanceOrderId orderId, int attempts) implements MaintenanceRelay {

        public Linked {
            if (attempts < 0) {
                throw new IllegalArgumentException("attempts must be >= 0");
            }
        }

        @Override
        public Optional<RelayError> recordedError() {
            return Optional.empty();
        }

        @Override
        public MaintenanceRelay linkTo(MaintenanceOrderId otherOrderId) {
            return this;
        }
    }

    /** Relé detenido por un fallo definitivo o por agotar los intentos. */
    record Failed(int attempts, RelayError error) implements MaintenanceRelay {

        public Failed {
            if (attempts < 1) {
                throw new IllegalArgumentException("attempts must be >= 1");
            }
        }

        @Override
        public Optional<RelayError> recordedError() {
            return Optional.of(error);
        }

        public Relaunched relaunch(Instant now) {
            return new Relaunched(now);
        }
    }

    /** Resultado de un intento de envío a `maintenance`. */
    sealed interface DeliveryResult {

        /** Hay una orden para el vehículo, nueva o ya activa. */
        record OrderObtained(MaintenanceOrderId orderId) implements DeliveryResult {
        }

        /** Fallo que puede resolverse repitiendo el envío. */
        record TransientFailure(RelayError error) implements DeliveryResult {
        }

        /** Fallo que se repetiría en cada envío. */
        record PermanentFailure(RelayError error) implements DeliveryResult {
        }
    }
}
