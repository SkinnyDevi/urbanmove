package com.urbanmove.identity.architecture.usecases.seeding;

import com.urbanmove.identity.architecture.model.account.UserAccount;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.UserWriter;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Caso de uso: sembrar de forma idempotente las cuentas iniciales de demostración. */
public final class SeedUsersUseCase implements SeedUsers {

    private final UserSeedSource userSeedSource;
    private final UserReader userReader;
    private final UserWriter userWriter;
    private final PasswordHasher passwordHasher;
    private final EventDispatcher eventDispatcher;
    private final Supplier<UUID> eventIdGenerator;
    private final Clock clock;

    public SeedUsersUseCase(
            UserSeedSource userSeedSource,
            UserReader userReader,
            UserWriter userWriter,
            PasswordHasher passwordHasher,
            EventDispatcher eventDispatcher,
            Supplier<UUID> eventIdGenerator,
            Clock clock) {
        this.userSeedSource = Objects.requireNonNull(userSeedSource, "userSeedSource");
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.userWriter = Objects.requireNonNull(userWriter, "userWriter");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
        this.eventIdGenerator = Objects.requireNonNull(eventIdGenerator, "eventIdGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        int created = 0;
        int skipped = 0;

        for (UserSeedSource.SeedUser seedUser : userSeedSource.load()) {
            if (userReader.findById(seedUser.userId()) instanceof Lookup.Found<UserAccount>) {
                skipped++;
                continue;
            }

            PasswordHash passwordHash = passwordHasher.hash(command.seedPassword());
            UserAccount.Registered registered = UserAccount.register(
                    seedUser.userId(),
                    seedUser.email(),
                    passwordHash,
                    seedUser.fullName(),
                    seedUser.roles(),
                    clock.instant());

            List<EventDispatcher.OutgoingEvent> outgoingEvents = registered.events().stream()
                    .map(event -> new EventDispatcher.OutgoingEvent(
                            eventIdGenerator.get(), command.correlationId(), event))
                    .toList();

            switch (userWriter.createSeeded(registered.account(), outgoingEvents)) {
                case UserWriter.CreateSeededOutcome.Created createdOutcome -> {
                    eventDispatcher.dispatch(outgoingEvents);
                    created++;
                }
                case UserWriter.CreateSeededOutcome.AlreadyExists existing -> skipped++;
            }
        }

        return new Result(created, skipped);
    }
}
