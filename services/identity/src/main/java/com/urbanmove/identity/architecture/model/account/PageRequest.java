package com.urbanmove.identity.architecture.model.account;

import java.util.Optional;

/** Página pedida: tamaño y cursor opaco de la anterior. */
public record PageRequest(int limit, Optional<String> cursor) {

    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 200;

    public PageRequest {
        if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between " + MIN_LIMIT + " and " + MAX_LIMIT);
        }
    }
}
