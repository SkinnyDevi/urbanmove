package com.urbanmove.identity.architecture.model.credential;

import com.urbanmove.identity.architecture.model.ParseResult;

import java.util.Locale;
import java.util.regex.Pattern;

/** Dirección de correo electrónico normalizada (recortada y en minúsculas). */
public record EmailAddress(String value) {

    public static final int MAX_LENGTH = 254;
    private static final int MAX_LOCAL_LENGTH = 64;
    private static final Pattern PATTERN = Pattern.compile(
            "^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
                    + "(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");

    public EmailAddress {
        switch (normalizeAndValidate(value)) {
            case ParseResult.Valid<String> valid -> value = valid.value();
            case ParseResult.Invalid<String> invalid ->
                    throw new IllegalArgumentException("Invalid email: " + invalid.reason());
        }
    }

    public static ParseResult<EmailAddress> parse(String raw) {
        return switch (normalizeAndValidate(raw)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new EmailAddress(valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> normalizeAndValidate(String raw) {
        if (raw == null) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        if (normalized.length() > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        if (!PATTERN.matcher(normalized).matches()) {
            return new ParseResult.Invalid<>("must be a valid email address");
        }
        int atIndex = normalized.indexOf('@');
        String localPart = normalized.substring(0, atIndex);
        if (localPart.length() > MAX_LOCAL_LENGTH
                || localPart.startsWith(".")
                || localPart.endsWith(".")
                || localPart.contains("..")) {
            return new ParseResult.Invalid<>("must be a valid email address");
        }
        return new ParseResult.Valid<>(normalized);
    }
}
