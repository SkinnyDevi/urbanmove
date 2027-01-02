package com.urbanmove.identity.architecture.ports.out.persistence.writing;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import java.util.List;

/** Puerto de salida para guardar una cuenta de demostración, sin clave de idempotencia. */
public interface SeedUserWriter {

    CreateSeededOutcome createSeeded(ActiveAccount account, List<EventDispatcher.OutgoingEvent> events);

    /** Resultado de persistir una cuenta sembrada de forma idempotente. */
    sealed interface CreateSeededOutcome {

        record Created() implements CreateSeededOutcome {}

        /** La cuenta o su correo ya existían. */
        record AlreadyExists() implements CreateSeededOutcome {}
    }
}
