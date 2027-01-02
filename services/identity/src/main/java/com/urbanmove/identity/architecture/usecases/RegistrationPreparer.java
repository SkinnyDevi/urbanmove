package com.urbanmove.identity.architecture.usecases;

import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.AccountChange;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Prepara el alta de una cuenta, sin guardarla: hash de la contraseña, estado inicial y eventos por publicar. */
public final class RegistrationPreparer {

    private final PasswordHasher passwordHasher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public RegistrationPreparer(PasswordHasher passwordHasher, Supplier<UUID> eventIdGenerator, Clock clock) {
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Prepared prepare(
            UserId userId,
            EmailAddress email,
            FullName fullName,
            NewPassword password,
            RoleSet roles,
            UUID correlationId) {
        AccountChange registration = ActiveAccount.register(
                userId, email, passwordHasher.hash(password), fullName, roles, clock.instant());
        return new Prepared(
                registration.account(),
                OutgoingEvents.wrap(registration.events(), correlationId, eventIdGenerator));
    }

    /** Cuenta todavía sin guardar y los eventos que deben guardarse con ella. */
    public record Prepared(ActiveAccount account, List<EventDispatcher.OutgoingEvent> events) {}
}
