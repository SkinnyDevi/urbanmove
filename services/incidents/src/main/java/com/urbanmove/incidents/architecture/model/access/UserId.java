package com.urbanmove.incidents.architecture.model.access;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.regex.Pattern;

/** Identificador de una cuenta de usuario (`usr-...`). */
public record UserId(String value) {

    private static final Pattern PATTERN = Pattern.compile("^usr-[a-z0-9-]+$");

    public UserId {
        validate(value).orThrow("userId");
    }

    public static ParseResult<UserId> parse(String raw) {
        return validate(raw).map(UserId::new);
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new Invalid<>("must match " + PATTERN);
        }
        return new Valid<>(raw);
    }
}
