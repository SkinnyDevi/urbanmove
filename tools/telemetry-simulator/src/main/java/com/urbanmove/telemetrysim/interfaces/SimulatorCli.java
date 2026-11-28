package com.urbanmove.telemetrysim.interfaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.telemetrysim.application.RunTickUseCase;
import com.urbanmove.telemetrysim.application.SimulationSettings;
import com.urbanmove.telemetrysim.application.TickReport;
import com.urbanmove.telemetrysim.domain.BatteryCellFailure;
import com.urbanmove.telemetrysim.domain.SimulatedVehicle;
import com.urbanmove.telemetrysim.domain.ZoneArea;
import com.urbanmove.telemetrysim.infrastructure.SeedFiles;
import com.urbanmove.telemetrysim.infrastructure.SimulatorConfig;
import com.urbanmove.telemetrysim.infrastructure.http.HttpCaller;
import com.urbanmove.telemetrysim.infrastructure.http.HttpFleetObserver;
import com.urbanmove.telemetrysim.infrastructure.http.HttpTelemetrySink;
import com.urbanmove.telemetrysim.infrastructure.http.ServiceToken;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Programa de terminal: envía telemetría simulada de toda la flota a telemetry cada pocos segundos. */
public final class SimulatorCli {

    private SimulatorCli() {
    }

    public static void main(String[] args) throws InterruptedException {
        SimulatorConfig config = SimulatorConfig.from(parse(args), System.getenv(), secretFromDotEnv());
        RunTickUseCase tick = build(config);
        System.out.println("Simulando telemetría hacia " + config.telemetryUrl() + " cada " + config.interval().toMillis()
                + " ms (" + config.simulatedTimePerTick().toMinutes() + " min simulados por paso). Ctrl+C para parar.");
        for (int i = 1; config.ticks() == 0 || i <= config.ticks(); i++) {
            try {
                TickReport report = tick.execute();
                System.out.println(report.describe());
            } catch (RuntimeException e) {
                System.out.println("paso " + i + " fallido, se reintentará en el siguiente: " + e.getMessage());
            }
            Thread.sleep(config.interval());
        }
    }

    static RunTickUseCase build(SimulatorConfig config) {
        ObjectMapper json = new ObjectMapper();
        Random random = new Random(config.seed());
        SeedFiles seeds = new SeedFiles();
        Map<String, ZoneArea> zones = seeds.zones(config.zonesFile());
        List<SimulatedVehicle> fleet = seeds.fleet(config.fleetFile(), zones, random);
        HttpCaller http = new HttpCaller(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
                Duration.ofSeconds(3), new ServiceToken(config.jwtSecret(), "svc-telemetry-simulator", Clock.systemUTC()),
                Duration.ofMillis(200));
        return new RunTickUseCase(fleet, zones, new HttpTelemetrySink(http, config.telemetryUrl(), json),
                new HttpFleetObserver(http, config.telemetryUrl(), json),
                List.of(new BatteryCellFailure(config.anomalyRate())),
                new SimulationSettings(config.simulatedTimePerTick(), config.ridingShare()), random, Clock.systemUTC());
    }

    static Map<String, String> parse(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (String arg : args) {
            if (!arg.startsWith("--") || !arg.contains("=")) {
                throw new IllegalArgumentException("Opción no válida: " + arg + " (usa --nombre=valor)");
            }
            options.put(arg.substring(2, arg.indexOf('=')), arg.substring(arg.indexOf('=') + 1));
        }
        return options;
    }

    private static String secretFromDotEnv() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path env = dir.resolve(".env");
            if (Files.isRegularFile(env) && Files.isRegularFile(dir.resolve("docker-compose.yml"))) {
                try {
                    return Files.readAllLines(env).stream().filter(line -> line.startsWith("JWT_SECRET="))
                            .map(line -> line.substring("JWT_SECRET=".length()).trim()).findFirst().orElse(null);
                } catch (IOException e) {
                    return null;
                }
            }
        }
        return null;
    }
}
