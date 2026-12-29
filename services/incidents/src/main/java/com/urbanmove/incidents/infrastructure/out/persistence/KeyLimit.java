package com.urbanmove.incidents.infrastructure.out.persistence;

import java.nio.charset.StandardCharsets;

/** Tamaño máximo que DynamoDB admite en cada parte de una clave: con más, la petición entera falla. */
enum KeyLimit {
    PARTITION(2048),
    SORT(1024);

    private final int maxBytes;

    KeyLimit(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    boolean admits(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }
}
