package com.urbanmove.identity.infrastructure.out.security;

import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;
import com.urbanmove.identity.architecture.ports.out.security.PasswordHasher;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Hash de contraseñas con PBKDF2-HMAC-SHA512 (OWASP), sal aleatoria de 16 bytes y comparación constante. */
public final class Pbkdf2PasswordHasher implements PasswordHasher {

    public static final String ALGORITHM = "PBKDF2WithHmacSHA512";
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
        this.dummyHash = hashOf("dummy-password-for-constant-work");
    }

    @Override
    public PasswordHash hash(NewPassword password) {
        return hashOf(password.value());
    }

    @Override
    public boolean verify(RawPassword password, PasswordHash hash) {
        return EncodedHash.parse(hash)
                .filter(stored -> stored.iterations() >= MIN_ITERATIONS)
                .filter(stored -> matches(password, stored))
                .isPresent();
    }

    @Override
    public void verifyDummy(RawPassword password) {
        verify(password, dummyHash);
    }

    PasswordHash dummyHash() {
        return dummyHash;
    }

    private PasswordHash hashOf(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        return new EncodedHash(iterations, salt, derive(password, salt, iterations, KEY_BITS)).encode();
    }

    /** {@code MessageDigest.isEqual} compara en tiempo constante. */
    private static boolean matches(RawPassword password, EncodedHash stored) {
        byte[] derived = derive(
                password.value(), stored.salt(), stored.iterations(), stored.key().length * Byte.SIZE);
        return MessageDigest.isEqual(derived, stored.key());
    }

    private static byte[] derive(String password, byte[] salt, int iterations, int keyBits) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, keyBits);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 derivation failed", e);
        } finally {
            spec.clearPassword();
        }
    }
}
