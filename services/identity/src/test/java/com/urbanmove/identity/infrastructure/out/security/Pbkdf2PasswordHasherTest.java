package com.urbanmove.identity.infrastructure.out.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.junit.jupiter.api.Test;

final class Pbkdf2PasswordHasherTest {

    @Test
    void rejectsIterationsBelowMinimum() {
        assertThrows(IllegalArgumentException.class, () -> new Pbkdf2PasswordHasher(209_999));
        assertThrows(IllegalArgumentException.class, () -> new Pbkdf2PasswordHasher(100_000));
        assertThrows(IllegalArgumentException.class, () -> new Pbkdf2PasswordHasher(0));
    }

    @Test
    void hashesWithPbkdf2Sha512Format16ByteSalt32ByteDerivedKeyAndRandomSalt() {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher(Pbkdf2PasswordHasher.MIN_ITERATIONS);
        NewPassword password = new NewPassword("StrongPassword2026!");

        PasswordHash first = hasher.hash(password);
        PasswordHash second = hasher.hash(password);

        assertNotEquals(first.value(), second.value(), "random salt must produce different hashes");
        String[] parts = first.value().split("\\$", -1);
        assertEquals(4, parts.length);
        assertEquals("pbkdf2_sha512", parts[0]);
        assertEquals("210000", parts[1]);
        byte[] salt = Base64.getDecoder().decode(parts[2]);
        byte[] derived = Base64.getDecoder().decode(parts[3]);
        assertEquals(16, salt.length, "salt must be 16 bytes");
        assertEquals(32, derived.length, "derived key must be 32 bytes (256 bits)");
    }

    @Test
    void verifiesMatchingAndNonMatchingPasswordsAndRejectsLegacySha256Hashes() throws Exception {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher();
        PasswordHash hash = hasher.hash(new NewPassword("StrongPassword2026!"));

        assertTrue(hasher.verify(new RawPassword("StrongPassword2026!"), hash));
        assertFalse(hasher.verify(new RawPassword("WrongPassword2026!"), hash));
        assertFalse(hasher.verify(new RawPassword("StrongPassword2026! "), hash));

        // Un hash pbkdf2_sha256 debe rechazarse: solo se admite pbkdf2_sha512.
        byte[] salt = new byte[16];
        for (int i = 0; i < salt.length; i++) {
            salt[i] = (byte) (i + 1);
        }
        PBEKeySpec spec = new PBEKeySpec("LegacyPassword2026!".toCharArray(), salt, 210_000, 256);
        byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        PasswordHash sha256Hash = new PasswordHash("pbkdf2_sha256$210000$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derived));
        assertFalse(hasher.verify(new RawPassword("LegacyPassword2026!"), sha256Hash));
    }

    @Test
    void rejectsMalformedOrWeakStoredHashes() {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher();
        RawPassword raw = new RawPassword("StrongPassword2026!");

        assertFalse(hasher.verify(raw, new PasswordHash("not-a-valid-hash")));
        assertFalse(hasher.verify(raw, new PasswordHash("bcrypt$210000$AAAA$BBBB")));
        assertFalse(hasher.verify(raw, new PasswordHash("pbkdf2_sha512$1000$AAAA$BBBB")));
        assertFalse(hasher.verify(raw, new PasswordHash("pbkdf2_sha512$210000$!!!$BBBB")));
    }

    @Test
    void verifyDummyExecutesFullPbkdf2WorkWithSameAlgorithmAndIterations() {
        Pbkdf2PasswordHasher hasher = new Pbkdf2PasswordHasher(Pbkdf2PasswordHasher.MIN_ITERATIONS);
        String[] dummyParts = hasher.dummyHash().value().split("\\$", -1);
        assertEquals(4, dummyParts.length);
        assertEquals("pbkdf2_sha512", dummyParts[0]);
        assertEquals("210000", dummyParts[1]);
        assertEquals(16, Base64.getDecoder().decode(dummyParts[2]).length);
        assertEquals(32, Base64.getDecoder().decode(dummyParts[3]).length);

        long startNanos = System.nanoTime();
        assertDoesNotThrow(() -> hasher.verifyDummy(new RawPassword("any-password")));
        long elapsedNanos = System.nanoTime() - startNanos;
        assertTrue(elapsedNanos > 5_000_000L, "Expected real PBKDF2 work, took " + elapsedNanos + " ns");
    }
}
