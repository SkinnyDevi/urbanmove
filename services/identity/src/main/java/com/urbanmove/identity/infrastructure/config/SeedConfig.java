package com.urbanmove.identity.infrastructure.config;

import java.util.Optional;

/** Cuentas de demostración; sin contraseña no se siembra ninguna. */
public record SeedConfig(String seedUsersFile, Optional<String> seedUsersPassword) {

    private static final String DEFAULT_FILE = "classpath:seed/users.json";

    public SeedConfig {
        if (seedUsersFile.isBlank()) {
            throw new IllegalArgumentException("SEED_USERS_FILE must not be blank");
        }
    }

    static SeedConfig from(Environment env) {
        return new SeedConfig(env.text("SEED_USERS_FILE", DEFAULT_FILE), env.optional("SEED_USERS_PASSWORD"));
    }

    @Override
    public String toString() {
        return "SeedConfig[seedUsersFile=" + seedUsersFile
                + ", seedUsersPassword=" + (seedUsersPassword.isPresent() ? "REDACTED" : "<none>")
                + "]";
    }
}
