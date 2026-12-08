package com.urbanmove.reservationexpiration.architecture;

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

/** Test JUnit puro de fronteras arquitectónicas de la Lambda reservation-expiration (ADR-008 D1, D2 y D6). */
final class ArchitectureBoundariesTest {

    private static final String BASE_PACKAGE = "com.urbanmove.reservationexpiration";
    private static final Path SERVICE_ROOT =
            Path.of("src/main/java/com/urbanmove/reservationexpiration");
    private static final Path ARCHITECTURE_ROOT = SERVICE_ROOT.resolve("architecture");
    private static final Path INFRASTRUCTURE_ROOT = SERVICE_ROOT.resolve("infrastructure");
    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([^;]+);\\s*$");

    @Test
    void architectureImportsOnlyJavaAndOwnArchitecturePackage() throws IOException {
        if (!Files.isDirectory(ARCHITECTURE_ROOT)) {
            return;
        }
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
        Path modelRoot = ARCHITECTURE_ROOT.resolve("model");
        if (!Files.isDirectory(modelRoot)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(modelRoot)) {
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
        Path portsInRoot = ARCHITECTURE_ROOT.resolve("ports/in");
        if (!Files.isDirectory(portsInRoot)) {
            return;
        }
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(portsInRoot)) {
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
            String rel = relative(file);
            for (String imported : readImports(file)) {
                if (imported.startsWith(BASE_PACKAGE + ".infrastructure.out.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.health.")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.config.")) {
                    violations.add(rel + " -> " + imported);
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
    void infrastructureOutSubfoldersDoNotImportEachOther() throws IOException {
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
                if (!ownSubfolder.equals(targetSubfolder)) {
                    violations.add(rel + " -> " + imported);
                }
            }
        }
        assertTrue(
                violations.isEmpty(),
                "infrastructure/out subfolders must not import each other (ADR-008 D1): " + violations);
    }

    @Test
    void portsInSubfoldersMirrorUsecasesSubfoldersWhenPresent() throws IOException {
        Path portsIn = ARCHITECTURE_ROOT.resolve("ports/in");
        Path usecases = ARCHITECTURE_ROOT.resolve("usecases");
        if (!Files.isDirectory(portsIn) && !Files.isDirectory(usecases)) {
            return;
        }
        assertTrue(Files.isDirectory(portsIn), "architecture/ports/in must exist when usecases exists");
        assertTrue(Files.isDirectory(usecases), "architecture/usecases must exist when ports/in exists");
        assertEquals(
                directSubfolders(portsIn),
                directSubfolders(usecases),
                "ports/in and usecases subfolders must match (ADR-008 D2)");
    }

    @Test
    void portsOutSubfoldersMirrorInfrastructureOutWhenPresent() throws IOException {
        Path infraOut = INFRASTRUCTURE_ROOT.resolve("out");
        if (!Files.isDirectory(infraOut)) {
            return;
        }
        Path portsOut = ARCHITECTURE_ROOT.resolve("ports/out");
        assertTrue(Files.isDirectory(portsOut), "architecture/ports/out must exist when infrastructure/out exists");
        assertEquals(
                directSubfolders(portsOut),
                directSubfolders(infraOut),
                "ports/out and infrastructure/out subfolders must match (ADR-008 D2)");
    }

    @Test
    void requireNonNullAppearsOnlyInConstructorsAndNoDuplicatedBatchSizeChecks() throws IOException {
        List<String> requireViolations = new ArrayList<>();
        List<String> batchSizeViolations = new ArrayList<>();
        Pattern methodDecl = Pattern.compile(
                "(?m)^\\s+(?:public|private|protected)\\s+(?:static\\s+)?(?:final\\s+)?(?!record\\b|class\\b|interface\\b|enum\\b)[\\w<>\\[\\],\\s?.]+\\s+(\\w+)\\s*\\(");
        Pattern batchSizeCheck = Pattern.compile("maxBatchSize\\s*<\\s*1|maxBatchSize\\s*>\\s*200");

        for (Path file : javaFilesUnder(SERVICE_ROOT)) {
            String rel = relative(file);
            String source = Files.readString(file, StandardCharsets.UTF_8);

            if (!rel.endsWith("/BatchSize.java") && batchSizeCheck.matcher(source).find()) {
                batchSizeViolations.add(rel);
            }

            if (!source.contains("requireNonNull")) {
                continue;
            }
            if (rel.startsWith("architecture/") && !rel.startsWith("architecture/usecases/")) {
                requireViolations.add(rel + " (outside usecases in architecture/)");
                continue;
            }
            // Dentro de cualquier clase de src/main, requireNonNull solo puede aparecer antes del primer método
            // (en constructores / constructores compactos de inyección).
            String simpleName = file.getFileName().toString().replace(".java", "");
            Matcher m = methodDecl.matcher(source);
            int firstMethodIdx = -1;
            String firstMethodName = "";
            while (m.find()) {
                if (!m.group(1).equals(simpleName)) {
                    firstMethodIdx = m.start();
                    firstMethodName = m.group(1);
                    break;
                }
            }
            if (firstMethodIdx != -1) {
                int lastRequireIdx = source.lastIndexOf("requireNonNull");
                if (lastRequireIdx > firstMethodIdx) {
                    requireViolations.add(rel + " (inside method after " + firstMethodName + ")");
                }
            }
        }
        assertTrue(
                requireViolations.isEmpty(),
                "Objects.requireNonNull is only allowed in DI constructors (ADR-008 D6): " + requireViolations);
        assertTrue(
                batchSizeViolations.isEmpty(),
                "maxBatchSize range validation (1..200) must live exclusively in BatchSize: " + batchSizeViolations);
    }

    private static String subfolderOf(Path root, Path file) {
        Path rel = root.relativize(file);
        return rel.getNameCount() >= 2 ? rel.getName(0).toString() : null;
    }

    private static List<Path> javaFilesUnder(Path directory) throws IOException {
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
    }

    private static List<String> directSubfolders(Path directory) throws IOException {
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
