package com.urbanmove.identity.architecture.usecases.account;

import com.urbanmove.identity.architecture.model.access.Role;
import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.in.account.RegisterUser;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.IdempotencyStore;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: registrar una cuenta nueva con idempotencia y publicación de UserRegistered. */
public final class RegisterUserUseCase implements RegisterUser {

    private static final String OPERATION = "REGISTER_USER";

    private final UserReader userReader;
    private final UserWriter userWriter;
    private final IdempotencyStore idempotencyStore;
    private final PasswordHasher passwordHasher;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UserId> userIdGenerator;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public RegisterUserUseCase(
            UserReader userReader,
            UserWriter userWriter,
            IdempotencyStore idempotencyStore,
            PasswordHasher passwordHasher,
            EventDispatcher eventDispatcher,
            Supplier<UserId> userIdGenerator,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.userWriter = Objects.requireNonNull(userWriter, "userWriter");
        this.idempotencyStore = Objects.requireNonNull(idempotencyStore, "idempotencyStore");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.userIdGenerator = Objects.requireNonNull(userIdGenerator, "userIdGenerator");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        String fingerprint = fingerprint(command.email(), command.fullName());

        if (idempotencyStore.find(command.idempotencyKey())
                instanceof Lookup.Found<IdempotencyStore.IdempotencyRecord>(
                        IdempotencyStore.IdempotencyRecord existing)) {
            return resolveExistingIdempotency(existing, fingerprint);
        }

        UserId userId = userIdGenerator.get();
        PasswordHash passwordHash = passwordHasher.hash(command.password());
        UserAccount.Registered registered = UserAccount.register(
                userId,
                command.email(),
                passwordHash,
                command.fullName(),
                RoleSet.of(Role.USER),
                clock.instant());

        List<EventDispatcher.OutgoingEvent> outgoingEvents = registered.events().stream()
                .map(event -> new EventDispatcher.OutgoingEvent(
                        eventIdGenerator.get(), command.correlationId(), event))
                .toList();

        IdempotencyStore.IdempotencyRecord idempotencyRecord =
                new IdempotencyStore.IdempotencyRecord(OPERATION, fingerprint, userId);

        return switch (userWriter.createWithRegistration(
                registered.account(), command.idempotencyKey(), idempotencyRecord, outgoingEvents)) {
            case UserWriter.CreateRegistrationOutcome.Created created -> {
                eventDispatcher.dispatch(outgoingEvents);
                yield new Result.Created(registered.account());
            }
            case UserWriter.CreateRegistrationOutcome.IdempotencyKeyConflict conflict ->
                    resolveIdempotencyConflict(command.idempotencyKey(), fingerprint);
            case UserWriter.CreateRegistrationOutcome.EmailConflict conflict ->
                    new Result.EmailAlreadyRegistered();
        };
    }

    private Result resolveIdempotencyConflict(UUID idempotencyKey, String expectedFingerprint) {
        return switch (idempotencyStore.find(idempotencyKey)) {
            case Lookup.Found<IdempotencyStore.IdempotencyRecord>(
                    IdempotencyStore.IdempotencyRecord existing) ->
                    resolveExistingIdempotency(existing, expectedFingerprint);
            case Lookup.NotFound<IdempotencyStore.IdempotencyRecord> missing ->
                    new Result.IdempotencyKeyReused();
        };
    }

    private Result resolveExistingIdempotency(
            IdempotencyStore.IdempotencyRecord existing, String expectedFingerprint) {
        if (!OPERATION.equals(existing.operation())
                || !expectedFingerprint.equals(existing.fingerprint())) {
            return new Result.IdempotencyKeyReused();
        }
        return switch (userReader.findById(existing.resourceId())) {
            case Lookup.Found<UserAccount>(UserAccount account) -> new Result.Replayed(account);
            case Lookup.NotFound<UserAccount> missing ->
                    throw new IllegalStateException(
                            "Idempotency record references missing user: "
                                    + existing.resourceId().value());
        };
    }

    private static String fingerprint(EmailAddress email, FullName fullName) {
        String canonical = email.value().length() + ":" + email.value()
                + "|" + fullName.value().length() + ":" + fullName.value();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
