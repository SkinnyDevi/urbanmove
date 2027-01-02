package com.urbanmove.identity.architecture.model.account;

import com.urbanmove.identity.architecture.model.IdFormat;
import com.urbanmove.identity.architecture.model.ParseResult;

/** Identificador único de una cuenta de usuario (`usr-...`). */
public record UserId(String value) {

    private static final IdFormat FORMAT = new IdFormat("^usr-[a-z0-9-]+$");

    public UserId {
        FORMAT.validate(value).orThrow("userId");
    }

    public static ParseResult<UserId> parse(String raw) {
        return FORMAT.validate(raw).map(UserId::new);
    }
}
