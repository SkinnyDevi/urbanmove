package com.urbanmove.identity.architecture.ports.out.persistence.writing;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import java.util.List;
import java.util.UUID;

/** Puerto de salida para dar de alta una cuenta en una única transacción. */
public interface UserRegistrationWriter {

    CreateRegistrationOutcome createWithRegistration(
            ActiveAccount account,
            UUID idempotencyKey,
            IdempotencyStore.IdempotencyRecord idempotencyRecord,
            List<EventDispatcher.OutgoingEvent> events);

    /** Resultado de guardar cuenta, candado de correo, clave de idempotencia y outbox en una transacción. */
    sealed interface CreateRegistrationOutcome {

        record Created() implements CreateRegistrationOutcome {}

        record IdempotencyKeyConflict() implements CreateRegistrationOutcome {}

        record EmailConflict() implements CreateRegistrationOutcome {}
    }
}
