package com.urbanmove.identity.architecture.usecases.seeding;

import com.urbanmove.identity.architecture.model.account.lifecycle.AccountChange;
import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.SeedUserWriter;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import com.urbanmove.identity.architecture.usecases.OutgoingEvents;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: sembrar de forma idempotente las cuentas iniciales de demostración. */
public final class SeedUsersUseCase implements SeedUsers {

    private final UserSeedSource userSeedSource;
    private final UserReader userReader;
    private final SeedUserWriter seedUserWriter;
    private final PasswordHasher passwordHasher;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public SeedUsersUseCase(
            UserSeedSource userSeedSource,
            UserReader userReader,
            SeedUserWriter seedUserWriter,
            PasswordHasher passwordHasher,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this.userSeedSource = Objects.requireNonNull(userSeedSource, "userSeedSource");
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.seedUserWriter = Objects.requireNonNull(seedUserWriter, "seedUserWriter");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        List<UserSeedSource.SeedUser> seedUsers = userSeedSource.load();
        int created = 0;
        for (UserSeedSource.SeedUser seedUser : seedUsers) {
            if (seed(seedUser, command)) {
                created++;
            }
        }
        return new Result(created, seedUsers.size() - created);
    }

    /** {@code false} si la cuenta o su correo ya existían. */
    private boolean seed(UserSeedSource.SeedUser seedUser, Command command) {
        return switch (userReader.findById(seedUser.userId())) {
            case Lookup.Found<UserAccount> _ -> false;
            case Lookup.NotFound<UserAccount> _ ->
                    create(newAccount(seedUser, command.seedPassword()), command.correlationId());
        };
    }

    private boolean create(AccountChange registration, UUID correlationId) {
        var outgoing = OutgoingEvents.wrap(registration.events(), correlationId, eventIdGenerator);
        return switch (seedUserWriter.createSeeded(registration.account(), outgoing)) {
            case SeedUserWriter.CreateSeededOutcome.Created _ -> {
                eventDispatcher.dispatch(outgoing);
                yield true;
            }
            case SeedUserWriter.CreateSeededOutcome.AlreadyExists _ -> false;
        };
    }

    private AccountChange newAccount(UserSeedSource.SeedUser seedUser, NewPassword password) {
        return ActiveAccount.register(
                seedUser.userId(),
                seedUser.email(),
                passwordHasher.hash(password),
                seedUser.fullName(),
                seedUser.roles(),
                clock.instant());
    }
}
