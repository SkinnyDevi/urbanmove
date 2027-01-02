package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.account.lifecycle.AccountChange;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRegistrationWriter;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.usecases.IdempotencyCheck;
import com.urbanmove.identity.architecture.usecases.IdempotentRequest;
import com.urbanmove.identity.architecture.usecases.OutgoingEvents;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: registrar una cuenta nueva con idempotencia y publicación de UserRegistered. */
public final class RegisterUserUseCase implements RegisterUser {

    private static final String OPERATION = "REGISTER_USER";

    private final IdempotencyCheck idempotency;
    private final UserRegistrationWriter registrationWriter;
    private final PasswordHasher passwordHasher;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UserId> userIdGenerator;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public RegisterUserUseCase(
            UserReader userReader,
            UserRegistrationWriter registrationWriter,
            IdempotencyStore idempotencyStore,
            PasswordHasher passwordHasher,
            EventDispatcher eventDispatcher,
            Supplier<UserId> userIdGenerator,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this.idempotency = new IdempotencyCheck(
                Objects.requireNonNull(idempotencyStore, "idempotencyStore"),
                Objects.requireNonNull(userReader, "userReader"));
        this.registrationWriter = Objects.requireNonNull(registrationWriter, "registrationWriter");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.userIdGenerator = Objects.requireNonNull(userIdGenerator, "userIdGenerator");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        IdempotentRequest request = IdempotentRequest.of(
                command.idempotencyKey(), OPERATION, command.email().value(), command.fullName().value());
        return replay(request).orElseGet(() -> register(command, request));
    }

    /** Vacío si la petición no se ha aplicado todavía. */
    private Optional<Result> replay(IdempotentRequest request) {
        return switch (idempotency.verdictOn(request)) {
            case IdempotencyCheck.Verdict.New _ -> Optional.empty();
            case IdempotencyCheck.Verdict.Repeated(var account) -> Optional.of(new Result.Replayed(account));
            case IdempotencyCheck.Verdict.KeyReused _ -> Optional.of(new Result.IdempotencyKeyReused());
        };
    }

    private Result register(Command command, IdempotentRequest request) {
        AccountChange registration = newAccount(command);
        ActiveAccount account = registration.account();
        var outgoing = OutgoingEvents.wrap(registration.events(), command.correlationId(), eventIdGenerator);
        var idempotencyRecord = request.recordFor(account.userId());
        return switch (registrationWriter.createWithRegistration(account, request.key(), idempotencyRecord, outgoing)) {
            case UserRegistrationWriter.CreateRegistrationOutcome.Created _ -> {
                eventDispatcher.dispatch(outgoing);
                yield new Result.Created(account);
            }
            case UserRegistrationWriter.CreateRegistrationOutcome.IdempotencyKeyConflict _ ->
                    replay(request).orElseGet(Result.IdempotencyKeyReused::new);
            case UserRegistrationWriter.CreateRegistrationOutcome.EmailConflict _ -> new Result.EmailAlreadyRegistered();
        };
    }

    private AccountChange newAccount(Command command) {
        return ActiveAccount.register(
                userIdGenerator.get(),
                command.email(),
                passwordHasher.hash(command.password()),
                command.fullName(),
                RoleSet.of(Role.USER),
                clock.instant());
    }
}
