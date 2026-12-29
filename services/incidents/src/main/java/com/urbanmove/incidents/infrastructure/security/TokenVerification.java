package com.urbanmove.incidents.infrastructure.security;

import com.urbanmove.incidents.architecture.model.access.Caller;

/** Resultado de verificar un token. */
public sealed interface TokenVerification {

    /** Token válido de alguien con al menos un rol oficial. */
    record Authenticated(Caller caller) implements TokenVerification {
    }

    /** Token válido, pero sin ningún rol oficial. */
    record WithoutRole() implements TokenVerification {
    }

    /** Token que no identifica a nadie. */
    record Rejected() implements TokenVerification {
    }
}
