package com.urbanmove.telemetrysim.infrastructure;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/** Opciones del simulador: --nombre=valor en la línea de órdenes, o la variable de entorno equivalente. */
public record SimulatorConfig(URI telemetryUrl, String jwtSecret, Duration interval, Duration simulatedTimePerTick,
                              double ridingShare, double anomalyRate, int ticks, long seed, String fleetFile,
                              String zonesFile) {
    public SimulatorConfig {
        Objects.requireNonNull(telemetryUrl);
        Objects.requireNonNull(jwtSecret);
        Objects.requireNonNull(interval);
        Objects.requireNonNull(simulatedTimePerTick);
    }

    public static SimulatorConfig from(Map<String, String> args, Map<String, String> env, String dotEnvSecret) {
        String secret = value(args, env, "jwt-secret", "JWT_SECRET", dotEnvSecret);
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Falta JWT_SECRET (variable de entorno, --jwt-secret o el fichero .env)");
        }
        return new SimulatorConfig(
                URI.create(value(args, env, "url", "TELEMETRY_URL", "http://localhost:8086")),
                secret,
                Duration.ofMillis(Long.parseLong(value(args, env, "interval-ms", "INTERVAL_MS", "5000"))),
                Duration.ofMinutes(Long.parseLong(value(args, env, "minutes-per-tick", "MINUTES_PER_TICK", "10"))),
                Double.parseDouble(value(args, env, "riding-share", "RIDING_SHARE", "0.3")),
                Double.parseDouble(value(args, env, "anomaly-rate", "ANOMALY_RATE", "0.002")),
                Integer.parseInt(value(args, env, "ticks", "TICKS", "0")),
                Long.parseLong(value(args, env, "seed", "SEED", "42")),
                value(args, env, "fleet", "FLEET_FILE", "classpath:seed/vehicles.json"),
                value(args, env, "zones", "ZONES_FILE", "classpath:seed/zones.json"));
    }

    private static String value(Map<String, String> args, Map<String, String> env, String arg, String var,
                                String fallback) {
        String fromArgs = args.get(arg);
        if (fromArgs != null) {
            return fromArgs;
        }
        String fromEnv = env.get(var);
        return fromEnv != null && !fromEnv.isBlank() ? fromEnv : fallback;
    }
}
