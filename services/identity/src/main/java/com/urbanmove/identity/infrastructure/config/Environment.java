package com.urbanmove.identity.infrastructure.config;

import java.util.Map;
import java.util.Optional;

/** Lectura tipada de variables de entorno; una variable en blanco cuenta como ausente. */
record Environment(Map<String, String> variables) {

    String required(String name) {
        return optional(name).orElseThrow(
                () -> new IllegalStateException("Missing required environment variable " + name));
    }

    Optional<String> optional(String name) {
        return Optional.ofNullable(variables.get(name)).filter(value -> !value.isBlank());
    }

    String text(String name, String fallback) {
        return optional(name).map(String::trim).orElse(fallback);
    }

    int integer(String name, int fallback) {
        return optional(name).map(raw -> parseInteger(name, raw)).orElse(fallback);
    }

    boolean flag(String name) {
        return Boolean.parseBoolean(text(name, "false"));
    }

    private static int parseInteger(String name, String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + name + ": " + raw, e);
        }
    }
}
