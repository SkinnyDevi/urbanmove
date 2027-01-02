package com.urbanmove.identity.infrastructure.out.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class EncodedHashTest {

    @Test
    void encodesTheStoredFormatAndReadsItBack() {
        PasswordHash encoded = new EncodedHash(210_000, new byte[] {1, 2, 3}, new byte[] {4, 5, 6}).encode();

        assertEquals("pbkdf2_sha512$210000$AQID$BAUG", encoded.value());
        EncodedHash parsed = EncodedHash.parse(encoded).orElseThrow();
        assertEquals(210_000, parsed.iterations());
        assertArrayEquals(new byte[] {1, 2, 3}, parsed.salt());
        assertArrayEquals(new byte[] {4, 5, 6}, parsed.key());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "not-a-valid-hash",
        "pbkdf2_sha256$210000$AQID$BAUG",
        "pbkdf2_sha512$210000$AQID",
        "pbkdf2_sha512$210000$AQID$BAUG$",
        "pbkdf2_sha512$many$AQID$BAUG",
        "pbkdf2_sha512$210000$!!!$BAUG",
        "pbkdf2_sha512$210000$AQID$!!!",
        "pbkdf2_sha512$210000$$BAUG",
        "pbkdf2_sha512$210000$AQID$"
    })
    void isEmptyWhenTheTextDoesNotFollowTheFormat(String stored) {
        assertTrue(EncodedHash.parse(new PasswordHash(stored)).isEmpty());
    }
}
