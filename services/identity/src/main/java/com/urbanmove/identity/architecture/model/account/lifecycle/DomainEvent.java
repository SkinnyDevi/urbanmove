package com.urbanmove.identity.architecture.model.account.lifecycle;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import java.time.Instant;

/** Evento de dominio emitido por el agregado de cuentas de identity. */
public sealed interface DomainEvent {

    Instant occurredAt();

    /** Evento publicado al dar de alta una cuenta para que profiles cree el perfil. */
    record UserRegistered(
            UserId userId, EmailAddress email, FullName fullName, Role role, Instant occurredAt)
            implements DomainEvent {}
}
