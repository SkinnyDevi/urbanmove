package com.urbanmove.maintenance.infrastructure.dynamo;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Cursor opaco de paginación: la clave de orden (fecha#id) de la última orden devuelta, en Base64 URL. */
final class OrderCursor {
    private static final Pattern SORT_KEY = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z#mnt-[a-z0-9-]+$");

    private OrderCursor() {
    }

    static String encode(String sortKey) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sortKey.getBytes(StandardCharsets.UTF_8));
    }

    static String decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String sortKey = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (SORT_KEY.matcher(sortKey).matches()) {
                return sortKey;
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new IllegalArgumentException("Invalid cursor");
    }
}
