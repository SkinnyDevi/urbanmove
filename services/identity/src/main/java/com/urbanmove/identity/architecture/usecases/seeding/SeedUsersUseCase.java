package com.urbanmove.identity.architecture.usecases.seeding;

import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.ports.out.Lookup;
import com.urbanmove.identity.architecture.ports.out.events.EventDispatcher;
import com.urbanmove.identity.architecture.ports.out.persistence.UserReader;
import com.urbanmove.identity.architecture.ports.out.persistence.writing.SeedUserWriter;
import com.urbanmove.identity.architecture.ports.out.seeding.UserSeedSource;
import com.urbanmove.identity.architecture.usecases.RegistrationPreparer;
import java.util.List;
import java.util.Objects;

/** Caso de uso: sembrar de forma idempotente las cuentas iniciales de demostración. */
public final class SeedUsersUseCase implements SeedUsers {

    private final UserSeedSource userSeedSource;
    private final UserReader userReader;
    private final RegistrationPreparer preparer;
    private final SeedUserWriter seedUserWriter;
    private final EventDispatcher eventDispatcher;

    public SeedUsersUseCase(
            UserSeedSource userSeedSource,
            UserReader userReader,
            RegistrationPreparer preparer,
            SeedUserWriter seedUserWriter,
            EventDispatcher eventDispatcher) {
        this.userSeedSource = Objects.requireNonNull(userSeedSource, "userSeedSource");
        this.userReader = Objects.requireNonNull(userReader, "userReader");
        this.preparer = Objects.requireNonNull(preparer, "preparer");
        this.seedUserWriter = Objects.requireNonNull(seedUserWriter, "seedUserWriter");
        this.eventDispatcher = Objects.requireNonNull(eventDispatcher, "eventDispatcher");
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
            case Lookup.NotFound<UserAccount> _ -> create(prepare(seedUser, command));
        };
    }

    private RegistrationPreparer.Prepared prepare(UserSeedSource.SeedUser seedUser, Command command) {
        return preparer.prepare(
                seedUser.userId(),
                seedUser.email(),
                seedUser.fullName(),
                command.seedPassword(),
                seedUser.roles(),
                command.correlationId());
    }

    private boolean create(RegistrationPreparer.Prepared prepared) {
        return switch (seedUserWriter.createSeeded(prepared.account(), prepared.events())) {
            case SeedUserWriter.CreateSeededOutcome.Created _ -> {
                eventDispatcher.dispatch(prepared.events());
                yield true;
            }
            case SeedUserWriter.CreateSeededOutcome.AlreadyExists _ -> false;
        };
    }
}
