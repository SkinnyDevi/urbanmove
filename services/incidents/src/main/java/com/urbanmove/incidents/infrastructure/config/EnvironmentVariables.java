package com.urbanmove.incidents.infrastructure.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.Optional;

/** Variables de entorno; una en blanco cuenta como ausente y los errores nombran la variable, nunca su valor. */
record EnvironmentVariables(Map<String, String> values) {

    private static final int MAX_PORT = 65_535;

    Optional<String> optional(String name) {
        return Optional.ofNullable(values.get(name)).filter(value -> !value.isBlank());
    }

    String required(String name) {
        return optional(name).orElseThrow(() -> invalid(name, "is required"));
    }

    /** El puerto 0 pide uno libre al sistema. */
    int port(String name, int fallback) {
        String value = optional(name).orElse(String.valueOf(fallback));
        if (!value.matches("[0-9]{1,5}") || Integer.parseInt(value) > MAX_PORT) {
            throw invalid(name, "must be an integer between 0 and " + MAX_PORT);
        }
        return Integer.parseInt(value);
    }

    /** Falso si falta. */
    boolean flag(String name) {
        return switch (optional(name).orElse("false")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw invalid(name, "must be true or false");
        };
    }

    Optional<URI> optionalUrl(String name) {
        return optional(name).map(value -> urlOf(name, value));
    }

    URI requiredUrl(String name) {
        return urlOf(name, required(name));
    }

    private static URI urlOf(String name, String value) {
        return httpUrl(value).orElseThrow(() -> invalid(name, "must be an absolute HTTP(S) URL"));
    }

    private static Optional<URI> httpUrl(String value) {
        try {
            return Optional.of(new URI(value)).filter(EnvironmentVariables::isHttp);
        } catch (URISyntaxException malformed) {
            return Optional.empty();
        }
    }

    private static boolean isHttp(URI url) {
        return url.getHost() != null
                && ("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()));
    }

    private static IllegalArgumentException invalid(String name, String rule) {
        return new IllegalArgumentException("Environment variable " + name + " " + rule);
    }
}
