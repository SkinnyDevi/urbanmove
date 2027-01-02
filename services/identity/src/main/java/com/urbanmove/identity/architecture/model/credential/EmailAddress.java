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
        value = normalizeAndValidate(value).orThrow("email");
    }

    public static ParseResult<EmailAddress> parse(String raw) {
        return normalizeAndValidate(raw).map(EmailAddress::new);
    }

    private static ParseResult<String> normalizeAndValidate(String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return new ParseResult.Invalid<>("must not be blank");
        }
        if (normalized.length() > MAX_LENGTH) {
            return new ParseResult.Invalid<>("must be at most " + MAX_LENGTH + " characters");
        }
        if (!PATTERN.matcher(normalized).matches() || !hasValidLocalPart(normalized)) {
            return new ParseResult.Invalid<>("must be a valid email address");
        }
        return new ParseResult.Valid<>(normalized);
    }

    private static boolean hasValidLocalPart(String email) {
        String localPart = email.substring(0, email.indexOf('@'));
        return localPart.length() <= MAX_LOCAL_LENGTH
                && !localPart.startsWith(".")
                && !localPart.endsWith(".")
                && !localPart.contains("..");
    }
}
