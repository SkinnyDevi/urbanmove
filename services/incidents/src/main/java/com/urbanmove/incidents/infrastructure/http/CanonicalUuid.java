package com.urbanmove.incidents.infrastructure.http;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.UUID;
import java.util.regex.Pattern;

/** UUID recibido con sus 36 caracteres; `UUID.fromString` admite también grupos más cortos. */
public record CanonicalUuid(UUID value) {

    private static final Pattern FORMAT = Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

    public static ParseResult<CanonicalUuid> parse(String raw) {
        return FORMAT.matcher(raw).matches()
                ? new Valid<>(new CanonicalUuid(UUID.fromString(raw)))
                : new Invalid<>("must be a UUID");
    }
}
