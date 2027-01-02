package com.urbanmove.identity.architecture.ports.in.seeding;

import com.urbanmove.identity.architecture.model.credential.NewPassword;
import java.util.UUID;

/** Puerto de entrada para sembrar de forma idempotente las cuentas de demostración. */
public interface SeedUsers {

    Result execute(Command command);

    /** Todas las cuentas sembradas comparten la contraseña. */
    record Command(NewPassword seedPassword, UUID correlationId) {}

    /** Cuentas creadas y cuentas omitidas porque ya existían. */
    record Result(int created, int skipped) {}
}
