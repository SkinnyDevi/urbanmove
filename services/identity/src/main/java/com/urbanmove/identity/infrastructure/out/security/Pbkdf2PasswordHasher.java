package com.urbanmove.identity.infrastructure.out.security;

import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Hash de contraseñas con PBKDF2-HMAC-SHA512 (OWASP), sal aleatoria de 16 bytes y comparación constante. */
public final class Pbkdf2PasswordHasher implements PasswordHasher {

    public static final String ALGORITHM = "PBKDF2WithHmacSHA512";
    public static final String FORMAT_PREFIX = "pbkdf2_sha512";
    public static final int MIN_ITERATIONS = 210_000;
    public static final int DEFAULT_ITERATIONS = 210_000;
    public static final int SALT_BYTES = 16;
    public static final int KEY_BITS = 256;

    private final int iterations;
    private final SecureRandom random;
    private final PasswordHash dummyHash;

    public Pbkdf2PasswordHasher() {
        this(DEFAULT_ITERATIONS);
    }

    public Pbkdf2PasswordHasher(int iterations) {
        if (iterations < MIN_ITERATIONS) {
            throw new IllegalArgumentException("PBKDF2 iterations must be at least " + MIN_ITERATIONS);
        }
        this.iterations = iterations;
        this.random = new SecureRandom();
        this.dummyHash = computeHash("dummy-password-for-constant-work".toCharArray(), randomSalt(), iterations);
    }

    @Override
    public PasswordHash hash(NewPassword password) {
        return computeHash(password.value().toCharArray(), randomSalt(), iterations);
    }

    @Override
    public boolean verify(RawPassword password, PasswordHash hash) {
        String[] parts = hash.value().split("\\$", -1);
        if (parts.length != 4 || !FORMAT_PREFIX.equals(parts[0])) {
            return false;
        }
        int parsedIterations;
        try {
            parsedIterations = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (parsedIterations < MIN_ITERATIONS) {
            return false;
        }

        byte[] salt;
        byte[] expected;
        try {
            salt = Base64.getDecoder().decode(parts[2]);
            expected = Base64.getDecoder().decode(parts[3]);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (salt.length == 0 || expected.length == 0) {
            return false;
        }

        byte[] actual = derive(password.value().toCharArray(), salt, parsedIterations, expected.length * 8);
        return MessageDigest.isEqual(actual, expected);
    }

    @Override
    public void verifyDummy(RawPassword password) {
        verify(password, dummyHash);
    }

    PasswordHash dummyHash() {
        return dummyHash;
    }

    private byte[] randomSalt() {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        return salt;
    }

    private static PasswordHash computeHash(char[] passwordChars, byte[] salt, int iterations) {
        byte[] derived = derive(passwordChars, salt, iterations, KEY_BITS);
        String encoded = FORMAT_PREFIX
                + "$" + iterations
                + "$" + Base64.getEncoder().encodeToString(salt)
                + "$" + Base64.getEncoder().encodeToString(derived);
        return new PasswordHash(encoded);
    }

    private static byte[] derive(char[] passwordChars, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(passwordChars, salt, iterations, keyBits);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 derivation failed", e);
        } finally {
            spec.clearPassword();
        }
    }
}
