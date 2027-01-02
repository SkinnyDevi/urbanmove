package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.UserRegistrationWriter;
import com.urbanmove.identity.architecture.usecases.IdempotencyCheck;
import com.urbanmove.identity.architecture.usecases.IdempotentRequest;
import com.urbanmove.identity.architecture.usecases.RegistrationPreparer;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Caso de uso: registrar una cuenta nueva con idempotencia y publicación de UserRegistered. */
public final class RegisterUserUseCase implements RegisterUser {

    private static final String OPERATION = "REGISTER_USER";

    private final IdempotencyCheck idempotency;
    private final RegistrationPreparer preparer;
    private final UserRegistrationWriter registrationWriter;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UserId> userIdGenerator;

    public RegisterUserUseCase(
            IdempotencyCheck idempotency,
            RegistrationPreparer preparer,
            UserRegistrationWriter registrationWriter,
            EventDispatcher eventDispatcher,
            Supplier<UserId> userIdGenerator) {
        this.idempotency = Objects.requireNonNull(idempotency, "idempotency");
        this.preparer = Objects.requireNonNull(preparer, "preparer");
        this.registrationWriter = Objects.requireNonNull(registrationWriter, "registrationWriter");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.userIdGenerator = Objects.requireNonNull(userIdGenerator, "userIdGenerator");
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
        var prepared = prepare(command);
        var account = prepared.account();
        return switch (registrationWriter.createWithRegistration(
                account, request.key(), request.recordFor(account.userId()), prepared.events())) {
            case UserRegistrationWriter.CreateRegistrationOutcome.Created _ -> {
                eventDispatcher.dispatch(prepared.events());
                yield new Result.Created(account);
            }
            case UserRegistrationWriter.CreateRegistrationOutcome.IdempotencyKeyConflict _ ->
                    replay(request).orElseGet(Result.IdempotencyKeyReused::new);
            case UserRegistrationWriter.CreateRegistrationOutcome.EmailConflict _ -> new Result.EmailAlreadyRegistered();
        };
    }

    private RegistrationPreparer.Prepared prepare(Command command) {
        return preparer.prepare(
                userIdGenerator.get(),
                command.email(),
                command.fullName(),
                command.password(),
                RoleSet.of(Role.USER),
                command.correlationId());
    }
}
