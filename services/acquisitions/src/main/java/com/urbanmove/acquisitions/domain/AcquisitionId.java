package com.urbanmove.acquisitions.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/** Identificador de una compra (acq-…). */
public record AcquisitionId(String value) {
    private static final Pattern FORMAT = Pattern.compile("^acq-[a-z0-9-]+$");

    public AcquisitionId {
        Objects.requireNonNull(value, "AcquisitionId");
        if (!FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("must match acq-[a-z0-9-]+");
        }
    }
}
