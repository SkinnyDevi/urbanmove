package com.urbanmove.identity.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.ports.in.seeding.SeedUsers;
import com.urbanmove.identity.architecture.usecases.RegistrationPreparer;
import com.urbanmove.identity.architecture.usecases.seeding.SeedUsersUseCase;
import com.urbanmove.identity.infrastructure.out.seeding.JsonUserSeedSource;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Siembra de las cuentas de demostración en el arranque, solo si hay contraseña configurada. */
final class DemoUserSeeding {

    private static final Logger log = LoggerFactory.getLogger(DemoUserSeeding.class);

    private final SeedConfig config;
    private final SeedUsers seedUsers;

    DemoUserSeeding(SeedConfig config, Persistence persistence, RegistrationPreparer preparer, ObjectMapper json) {
        this.config = config;
        this.seedUsers = new SeedUsersUseCase(
                new JsonUserSeedSource(config.seedUsersFile(), json),
                persistence.reader(),
                preparer,
                persistence.seedWriter(),
                persistence.outbox());
    }

    void run() {
        config.seedUsersPassword().ifPresentOrElse(
                this::seed,
                () -> log.warn("SEED_USERS_PASSWORD is not configured; skipping demo user seeding"));
    }

    private void seed(String rawPassword) {
        NewPassword password = NewPassword.parse(rawPassword).orThrow("SEED_USERS_PASSWORD");
        SeedUsers.Result seeded = seedUsers.execute(new SeedUsers.Command(password, UUID.randomUUID()));
        log.atInfo()
                .addKeyValue("created", seeded.created())
                .addKeyValue("skipped", seeded.skipped())
                .log("Demo users seed completed");
    }
}
