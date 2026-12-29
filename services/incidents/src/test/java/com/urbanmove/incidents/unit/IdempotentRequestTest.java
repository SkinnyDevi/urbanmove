package com.urbanmove.incidents.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.urbanmove.incidents.architecture.usecases.IdempotentRequest;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Huella de una petición idempotente. */
class IdempotentRequestTest {

    private static final UUID KEY = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void theSameContentGivesTheSameFingerprint() {
        assertEquals(IdempotentRequest.of(KEY, "REJECT", "a", "b"), IdempotentRequest.of(KEY, "REJECT", "a", "b"));
    }

    @Test
    void theFingerprintIsTheHashOfEveryFieldWithItsLength() {
        assertEquals(
                "661bd5710edc4a16fbe2037dc94fd39cb0237f960ea7de61e5e77b6b773f1ab1",
                fingerprint("START", "usr-1"));
    }

    @Test
    void movingTextBetweenFieldsChangesTheFingerprint() {
        String original = fingerprint("REJECT", "ab", "c");
        assertNotEquals(original, fingerprint("REJECT", "a", "bc"));
        assertNotEquals(original, fingerprint("REJECTab", "c"));
        assertNotEquals(original, fingerprint("REJECT", "ab", "c", ""));
        assertNotEquals(fingerprint("REJECT", "a1:b"), fingerprint("REJECT", "a", "b"));
    }

    private static String fingerprint(String operation, String... fields) {
        return IdempotentRequest.of(KEY, operation, fields).fingerprint();
    }
}
