package com.urbanmove.history.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/** Identificador de usuario con el formato de los contratos (common.schema.json: ^usr-[a-z0-9-]+$). */
public record UserId(String value) {
    private static final Pattern FORMAT = Pattern.compile("^usr-[a-z0-9-]+$");

    public UserId {
        Objects.requireNonNull(value, "userId");
        if (!FORMAT.matcher(value).matches()) 
            throw new IllegalArgumentException("Invalid userId: " + value);
    }

    @Override
    public String toString() {
        return value;
    }
}
