package com.urbanmove.analytics.infrastructure.out.persistence;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/** Cursor opaco Base64URL para paginación de `dm_users` (`offset=<n>`). */
public final class UserCursor {

    private static final String PREFIX = "offset=";

    private UserCursor() {
    }

    public static String encode(int offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0");
        }
        String raw = PREFIX + offset;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static int decode(String cursor) {
        Objects.requireNonNull(cursor, "cursor");
        if (cursor.isBlank()) {
            throw new IllegalArgumentException("cursor must not be blank");
        }
        String decoded;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            decoded = new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cursor encoding", e);
        }
        if (!decoded.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Invalid cursor format");
        }
        int offset;
        try {
            offset = Integer.parseInt(decoded.substring(PREFIX.length()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid cursor offset", e);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("Cursor offset must be >= 0");
        }
        return offset;
    }
}
