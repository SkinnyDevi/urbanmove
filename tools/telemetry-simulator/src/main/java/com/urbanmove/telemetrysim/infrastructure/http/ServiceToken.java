package com.urbanmove.telemetrysim.infrastructure.http;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** JWT HS256 de servicio (rol admin), el mismo formato que validan los servicios; se renueva antes de caducar. */
public final class ServiceToken {
    private static final Duration TTL = Duration.ofMinutes(15);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final byte[] secret;
    private final String subject;
    private final Clock clock;
    private String token;
    private Instant renewAt = Instant.EPOCH;

    public ServiceToken(String secret, String subject, Clock clock) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        if (this.secret.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must have at least 32 bytes");
        }
        this.subject = subject;
        this.clock = clock;
    }

    public synchronized String bearer() {
        Instant now = clock.instant();
        if (!now.isBefore(renewAt)) {
            token = sign(now);
            renewAt = now.plus(TTL).minusSeconds(60);
        }
        return "Bearer " + token;
    }

    private String sign(Instant now) {
        String header = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String claims = B64.encodeToString(("{\"sub\":\"" + subject + "\",\"roles\":[\"admin\"],\"iat\":"
                + now.getEpochSecond() + ",\"exp\":" + now.plus(TTL).getEpochSecond() + "}")
                .getBytes(StandardCharsets.UTF_8));
        String input = header + "." + claims;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return input + "." + B64.encodeToString(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot sign the service token", e);
        }
    }
}
