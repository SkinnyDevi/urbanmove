package com.urbanmove.identity.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Test JUnit puro de fronteras arquitectónicas del servicio identity (ADR-008 D1, D2, D6 y D9). */
final class ArchitectureBoundariesTest {

    private static final String BASE_PACKAGE = "com.urbanmove.identity";
    private static final Path SERVICE_ROOT =
            resolveModuleRoot().resolve("src/main/java/com/urbanmove/identity");
    private static final Path ARCHITECTURE_ROOT = SERVICE_ROOT.resolve("architecture");
    private static final Path INFRASTRUCTURE_ROOT = SERVICE_ROOT.resolve("infrastructure");
    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([^;]+);\\s*$");
    private static final Pattern NULL_LITERAL = Pattern.compile("\\bnull\\b");
    private static final Pattern NULL_BOUNDARY_GUARD = Pattern.compile("\\b(?:raw|rawRoles|role)\\s*==\\s*null\\b");
    private static final Pattern EXPLICIT_TYPE_CAST =
            Pattern.compile("\\(\\s*[A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*\\s*\\)\\s*[a-zA-Z_(]");
    private static final Pattern SUPPLIER_DECL = Pattern.compile("\\bSupplier<[^>]+>\\s+(\\w+)");
    private static final Pattern DOT_GET_CALL = Pattern.compile("([\\w)]+)\\s*\\.\\s*get\\s*\\(\\s*\\)");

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
    void onlyOutboxStoreUsesDynamoDbWithinOutEvents() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(INFRASTRUCTURE_ROOT.resolve("out/events"))) {
            for (String imported : readImports(file)) {
                if (imported.startsWith("software.amazon.awssdk.services.dynamodb.")
                        && !file.endsWith("OutboxStore.java")) {
                    violations.add(relative(file) + " -> " + imported);
                }
            }
        }
        assertTrue(violations.isEmpty(), "Only OutboxStore may use DynamoDB within out/events: " + violations);
    }

    @Test
    void portsInSubfoldersMirrorUsecasesSubfolders() throws IOException {
        List<String> portsInDirs = directSubfolders(ARCHITECTURE_ROOT.resolve("ports/in"));
        List<String> usecasesDirs = directSubfolders(ARCHITECTURE_ROOT.resolve("usecases"));
        assertEquals(portsInDirs, usecasesDirs, "ports/in and usecases subfolders must match (ADR-008 D2)");
    }

    @Test
    void portsOutSubfoldersMirrorInfrastructureOut() throws IOException {
        Path infraOut = INFRASTRUCTURE_ROOT.resolve("out");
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

    @Test
    void architectureHasNoNullLiteralsExplicitCastsOrOptionalGetB10() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFilesUnder(ARCHITECTURE_ROOT)) {
            String rel = relative(file);
            String source = Files.readString(file, StandardCharsets.UTF_8);
            violations.addAll(findArchitectureStyleViolations(rel, source));
        }
        assertTrue(
                violations.isEmpty(),
                "Forbidden null/cast/Optional.get() in architecture/ (ADR-008 D9): " + violations);

        // Autoverificación del detector: captura código real e ignora comentarios y strings
        String cleanWithCommentsAndStrings = """
                class Sample {
                    // null (Caller.Human) caller command.userId().get()
                    /* yield null; */
                    String msg = "null (Caller.Human) opt.get()";
                    String block = \"\"\"
                            null (Caller.Human) opt.get()
                            \"\"\";
                }
                """;
        assertTrue(findArchitectureStyleViolations("architecture/usecases/Sample.java", cleanWithCommentsAndStrings).isEmpty());

        String dirty = """
                class Bad {
                    Object f(java.util.Optional<String> opt, Object caller) {
                        Object x = null;
                        Caller.Human h = (Caller.Human) caller;
                        return opt.get();
                    }
                }
                """;
        List<String> detected = findArchitectureStyleViolations("architecture/usecases/Bad.java", dirty);
        assertEquals(3, detected.size(), "Expected null, cast and Optional.get() violations: " + detected);
    }

    private static List<String> findArchitectureStyleViolations(String rel, String source) {
        String code = stripCommentsAndStrings(source);
        List<String> violations = new ArrayList<>();

        // 1. Literales null (en usecases/ y ports/ ninguno; en model/ solo guardas de parseo raw == null)
        String codeForNullCheck = rel.startsWith("architecture/model/")
                ? NULL_BOUNDARY_GUARD.matcher(code).replaceAll("RAW_CHECK")
                : code;
        if (NULL_LITERAL.matcher(codeForNullCheck).find()) {
            violations.add(rel + " (null literal)");
        }

        // 2. Conversiones de tipo explícitas como (Caller.Human)
        Matcher castMatcher = EXPLICIT_TYPE_CAST.matcher(code);
        if (castMatcher.find()) {
            violations.add(rel + " (explicit cast: " + castMatcher.group().trim() + ")");
        }

        // 3. Optional.get() (permitiendo únicamente Supplier.get() sobre campos/variables Supplier<...>)
        Set<String> supplierNames = new HashSet<>();
        Matcher supMatcher = SUPPLIER_DECL.matcher(code);
        while (supMatcher.find()) {
            supplierNames.add(supMatcher.group(1));
        }
        Matcher getMatcher = DOT_GET_CALL.matcher(code);
        while (getMatcher.find()) {
            String receiver = getMatcher.group(1);
            if (!supplierNames.contains(receiver)) {
                violations.add(rel + " (Optional.get() on " + receiver + ")");
                break;
            }
        }
        return violations;
    }

    private static String stripCommentsAndStrings(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int n = source.length();
        int i = 0;
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i + 1 < n && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(i + 2, n);
                out.append(' ');
            } else if (c == '"' && i + 2 < n && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"') {
                i += 3;
                while (i + 2 < n
                        && !(source.charAt(i) == '"' && source.charAt(i + 1) == '"' && source.charAt(i + 2) == '"')) {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        i += 2;
                    } else {
                        i++;
                    }
                }
                i = Math.min(i + 3, n);
                out.append(' ');
            } else if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < n && source.charAt(i) != quote) {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        i += 2;
                    } else {
                        i++;
                    }
                }
                i = Math.min(i + 1, n);
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isAllowedOutboxCoupling(String rel, String imported) {
        if ("infrastructure/out/persistence/transaction/TransactionItems.java".equals(rel)
                && (imported.equals(BASE_PACKAGE + ".infrastructure.out.events.EventEnvelopes")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.out.events.EventEnvelopes."))) {
            return true;
        }
        return "infrastructure/out/events/OutboxStore.java".equals(rel)
                && (imported.equals(BASE_PACKAGE + ".infrastructure.out.persistence.IdentityTable")
                        || imported.startsWith(BASE_PACKAGE + ".infrastructure.out.persistence.IdentityTable."));
    }

    private static String subfolderOf(Path root, Path file) {
        Path rel = root.relativize(file);
        return rel.getNameCount() >= 2 ? rel.getName(0).toString() : null;
    }

    private static List<Path> javaFilesUnder(Path directory) throws IOException {
        assertTrue(Files.isDirectory(directory), "Required source directory does not exist: " + directory);
        List<Path> files;
        try (Stream<Path> stream = Files.walk(directory)) {
            files = stream.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
        assertFalse(files.isEmpty(), "Expected at least one Java file under: " + directory);
        return files;
    }

    private static List<String> directSubfolders(Path directory) throws IOException {
        assertTrue(Files.isDirectory(directory), "Required directory does not exist: " + directory);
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

    private static Path resolveModuleRoot() {
        try {
            Path testClasses = Path.of(
                    ArchitectureBoundariesTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path moduleRoot = testClasses.getParent().getParent();
            assertTrue(
                    Files.isDirectory(moduleRoot.resolve("src/main/java")),
                    "Resolved module root does not contain src/main/java: " + moduleRoot);
            return moduleRoot;
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot resolve module root", e);
        }
    }
}
