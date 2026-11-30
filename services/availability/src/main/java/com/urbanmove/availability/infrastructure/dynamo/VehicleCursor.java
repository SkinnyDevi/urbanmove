package com.urbanmove.availability.infrastructure.dynamo;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Cursor opaco de paginación: la clave zona#tipo#vehículo del último vehículo devuelto, en Base64 URL. */
final class VehicleCursor {
    private static final Pattern SORT_KEY = Pattern.compile("^[a-z0-9-]+#(BIKE|SCOOTER)#veh-[a-z0-9-]+$");

    private VehicleCursor() {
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
