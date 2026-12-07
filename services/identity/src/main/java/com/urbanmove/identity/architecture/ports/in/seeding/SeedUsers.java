package com.urbanmove.identity.architecture.ports.in.seeding;

import com.urbanmove.identity.architecture.model.credential.NewPassword;

import java.util.UUID;

/** Puerto de entrada para sembrar de forma idempotente las cuentas de demostración. */
public interface SeedUsers {

    Result execute(Command command);

    /** Comando de siembra con la contraseña común oculta en `toString`. */
    record Command(NewPassword seedPassword, UUID correlationId) {

        @Override
        public String toString() {
            return "Command[seedPassword=REDACTED, correlationId=" + correlationId + "]";
        }
    }

    /** Resumen del proceso de siembra con cuentas creadas y omitidas. */
    record Result(int created, int skipped) {
    }
}
