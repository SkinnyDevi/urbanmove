package com.urbanmove.reservations.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Test JUnit puro de fronteras arquitectónicas del servicio reservations (ADR-008 D1, D2 y D6). */
final class ArchitectureBoundariesTest {

    private static final String BASE_PACKAGE = "com.urbanmove.reservations";
    private static final Path SERVICE_ROOT =
            Path.of("src/main/java/com/urbanmove/reservations");
    private static final Path ARCHITECTURE_ROOT = SERVICE_ROOT.resolve("architecture");
    private static final Path INFRASTRUCTURE_ROOT = SERVICE_ROOT.resolve("infrastructure");
    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([^;]+);\\s*$");

    @Test
    void architectureImportsOnlyJavaAndOwnArchitecturePackage() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(ARCHITECTURE_ROOT)) {
            for (String imported : readImports(file)) {
                boolean allowed = imported.startsWith("java.")
                        || imported.startsWith(BASE_PACKAGE + ".architecture.");
                if (!allowed) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(violations.isEmpty(), "Forbidden imports in architecture/: " + violations);
    }

    @Test
    void modelDoesNotImportPortsOrUsecases() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(ARCHITECTURE_ROOT.resolve("model"))) {
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".architecture.ports.")
                        || imported.startsWith(BASE_PACKAGE + ".architecture.usecases.")) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(violations.isEmpty(), "Model must not import ports or usecases: " + violations);
    }

    @Test
    void portsInDoNotImportPortsOut() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(ARCHITECTURE_ROOT.resolve("ports/in"))) {
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".architecture.ports.out.")) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(violations.isEmpty(), "ports/in must not import ports/out: " + violations);
    }

    @Test
    void infrastructureInDoesNotImportOutHealthOrConfig() throws IOException {
        Path infraIn = INFRASTRUCTURE_ROOT.resolve("in");
        if (!Files.isDirectory(infraIn)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(infraIn)) {
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".infrastructure.out.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.health.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.config.")) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(
                violations.isEmpty(),
                "infrastructure/in must not import infrastructure/out, health or config: " + violations);
    }

    @Test
    void infrastructureOutDoesNotImportInHealthOrConfig() throws IOException {
        Path infraOut = INFRASTRUCTURE_ROOT.resolve("out");
        if (!Files.isDirectory(infraOut)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(infraOut)) {
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".infrastructure.in.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.health.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.config.")) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(
                violations.isEmpty(),
                "infrastructure/out must not import infrastructure/in, health or config: " + violations);
    }

    @Test
    void noInfrastructureOutsideConfigImportsConfig() throws IOException {
        if (!Files.isDirectory(INFRASTRUCTURE_ROOT)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(INFRASTRUCTURE_ROOT)) {
            String rel = relative(file);
            if (rel.startsWith("infrastructure/config/")) {
                continue;
            }
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".infrastructure.config.")) {
                    violations.add(rel + " -> " + imported);
                }
            }
        }
        assertTrue(
                violations.isEmpty(),
                "Only infrastructure/config may import infrastructure.config.*: " + violations);
    }

    @Test
    void infrastructureOutSubfoldersDoNotImportEachOtherExceptDocumentedOutbox() throws IOException {
        Path infraOut = INFRASTRUCTURE_ROOT.resolve("out");
        if (!Files.isDirectory(infraOut)) {
            return;
        }
        String outPrefix = BASE_PACKAGE + ".infrastructure.out.";
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(infraOut)) {
            String rel = relative(file);
            String ownSubfolder = subfolderOf(infraOut, file);
            if (ownSubfolder == null) {
                continue;
            }
            for (String imported : readImports(file)) {
                if (!imported.startsWith(outPrefix)) {
                    continue;
                }
                String rest = imported.substring(outPrefix.length());
                int dot = rest.indexOf('.');
                if (dot <= 0) {
                    continue;
                }
                String targetSubfolder = rest.substring(0, dot);
                if (ownSubfolder.equals(targetSubfolder)) {
                    continue;
                }
                if (isAllowedOutboxCoupling(rel, imported)) {
                    continue;
                }
                violations.add(rel + " -> " + imported);
            }
        }
        assertTrue(
                violations.isEmpty(),
                "infrastructure/out subfolders must not import each other (ADR-008 D1): " + violations);
    }

    @Test
    void portsInSubfoldersMirrorUsecasesSubfolders() throws IOException {
        List<String> portsInDirs = directSubfolders(ARCHITECTURE_ROOT.resolve("ports/in"));
        List<String> usecasesDirs = directSubfolders(ARCHITECTURE_ROOT.resolve("usecases"));
        assertEquals(portsInDirs, usecasesDirs, "ports/in and usecases subfolders must match (ADR-008 D2)");
    }

    @Test
    void portsOutSubfoldersMirrorInfrastructureOutWhenPresent() throws IOException {
        Path infraOut = INFRASTRUCTURE_ROOT.resolve("out");
        if (!Files.isDirectory(infraOut)) {
            return;
        }
        List<String> portsOutDirs = directSubfolders(ARCHITECTURE_ROOT.resolve("ports/out"));
        List<String> infraOutDirs = directSubfolders(infraOut);
        assertEquals(portsOutDirs, infraOutDirs, "ports/out and infrastructure/out subfolders must match (ADR-008 D2)");
    }

    @Test
    void requireNonNullAppearsOnlyInUseCaseConstructorsWithinArchitecture() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(ARCHITECTURE_ROOT)) {
            String rel = relative(file);
            String source = Files.readString(file, StandardCharsets.UTF_8);
            if (!source.contains("requireNonNull")) {
                continue;
            }
            if (!rel.startsWith("architecture/usecases/")) {
                violations.add(rel + " (outside usecases)");
                continue;
            }
            int executeIndex = source.indexOf("execute(");
            int lastRequireIndex = source.lastIndexOf("requireNonNull");
            if (executeIndex != -1 && lastRequireIndex > executeIndex) {
                violations.add(rel + " (after execute method)");
            }
        }
        assertTrue(
                violations.isEmpty(),
                "Objects.requireNonNull is only allowed in DI constructors (ADR-008 D6): " + violations);
    }

    private static boolean isAllowedOutboxCoupling(String rel, String imported) {
        if ("infrastructure/out/persistence/DynamoReservationWriter.java".equals(rel)
                && (imported.equals(BASE_PACKAGE + ".infrastructure.out.events.EventEnvelopes")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.out.events.EventEnvelopes."))) {
            return true;
        }
        return "infrastructure/out/events/SnsOutboxPublisher.java".equals(rel)
                && (imported.equals(BASE_PACKAGE + ".infrastructure.out.persistence.ReservationsTable")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.out.persistence.ReservationsTable."));
    }

    private static String subfolderOf(Path root, Path file) {
        Path rel = root.relativize(file);
        return rel.getNameCount() >= 2 ? rel.getName(0).toString() : null;
    }

    private static List<Path> javaFilesUnder(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
    }

    private static List<String> directSubfolders(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static List<String> readImports(Path file) throws IOException {
        List<String> imports = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Matcher matcher = IMPORT_PATTERN.matcher(line);
            if (matcher.matches()) {
                imports.add(matcher.group(1));
            }
        }
        return imports;
    }

    private static String relative(Path file) {
        return SERVICE_ROOT.relativize(file).toString().replace('\\', '/');
    }
}
