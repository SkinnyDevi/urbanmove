package com.urbanmove.analytics.architecture.model.common;

import com.urbanmove.analytics.architecture.model.ParseResult;

import java.util.regex.Pattern;

/** Franja horaria de agregación de viajes (`HH-HH` o `HH:00-HH:00`). */
public record TimeSlotLabel(String value) {

    private static final Pattern PATTERN = Pattern.compile("^\\d{2}-\\d{2}$|^\\d{2}:00-\\d{2}:00$");

    public TimeSlotLabel {
        if (validate(value) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid timeSlot: " + invalid.reason());
        }
    }

    public static ParseResult<TimeSlotLabel> parse(String raw) {
        return switch (validate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new TimeSlotLabel(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(String raw) {
        if (raw == null || !PATTERN.matcher(raw).matches()) {
            return new ParseResult.Invalid<>("must match ^\\d{2}-\\d{2}$|^\\d{2}:00-\\d{2}:00$");
        }
        return new ParseResult.Valid<>(raw);
    }
}
