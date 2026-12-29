package com.urbanmove.incidents.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.PackageTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.lang.model.element.Name;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Test JUnit puro de fronteras arquitectónicas del servicio incidents (ADR-008 D1, D2 y D6). */
final class ArchitectureBoundariesTest {

    private static final Path SERVICE_ROOT = Path.of("src/main/java/com/urbanmove/incidents");
    private static final String ARCHITECTURE = "com.urbanmove.incidents.architecture.";
    private static final String INFRASTRUCTURE = "com.urbanmove.incidents.infrastructure.";

    @ParameterizedTest
    @ValueSource(strings = {
        "architecture/model", "architecture/ports/in", "architecture/ports/out", "architecture/usecases"
    })
    void coreFoldersExistAndContainCode(String folder) throws IOException {
        long types = parse(folder).stream()
                .mapToLong(unit -> unit.getTypeDecls().size())
                .sum();
        assertTrue(types > 0, folder + " must exist and contain code (ADR-008 D1)");
    }

    @Test
    void architectureUsesOnlyJavaAndItsOwnPackage() throws IOException {
        assertNoReference(
                "architecture",
                name -> !startsWithAny(name, "java.", ARCHITECTURE),
                "architecture must use only java.* and its own package (ADR-008 D1)");
    }

    @Test
    void modelDoesNotUsePortsOrUsecases() throws IOException {
        assertNoReference(
                "architecture/model",
                name -> startsWithAny(name, ARCHITECTURE + "ports.", ARCHITECTURE + "usecases."),
                "model must not use ports or usecases (ADR-008 D1)");
    }

    @Test
    void portsInDoNotUsePortsOut() throws IOException {
        assertNoReference(
                "architecture/ports/in",
                name -> name.startsWith(ARCHITECTURE + "ports.out."),
                "ports/in must not use ports/out (ADR-008 D1)");
    }

    @Test
    void infrastructureInDoesNotUseOutHealthOrConfig() throws IOException {
        assertNoReference(
                "infrastructure/in",
                name -> startsWithAny(
                        name, INFRASTRUCTURE + "out.", INFRASTRUCTURE + "health.", INFRASTRUCTURE + "config."),
                "infrastructure/in must not use infrastructure/out, health or config (ADR-008 D1)");
    }

    @Test
    void infrastructureOutDoesNotUseInHealthOrConfig() throws IOException {
        assertNoReference(
                "infrastructure/out",
                name -> startsWithAny(
                        name, INFRASTRUCTURE + "in.", INFRASTRUCTURE + "health.", INFRASTRUCTURE + "config."),
                "infrastructure/out must not use infrastructure/in, health or config (ADR-008 D1)");
    }

    @Test
    void nothingOutsideConfigUsesConfig() throws IOException {
        List<String> violations = referencesUnder("").stream()
                .filter(reference -> !reference.file().startsWith("infrastructure/config/"))
                .filter(reference -> reference.name().startsWith(INFRASTRUCTURE + "config."))
                .map(Reference::toString)
                .toList();
        assertEquals(List.of(), violations, "Only infrastructure/config may use its own package (ADR-008 D1)");
    }

    @Test
    void infrastructureOutSubfoldersDoNotUseEachOther() throws IOException {
        List<String> subfolders = directSubfolders("infrastructure/out");
        for (String own : subfolders) {
            String[] siblings = subfolders.stream()
                    .filter(subfolder -> !subfolder.equals(own))
                    .map(sibling -> INFRASTRUCTURE + "out." + sibling + ".")
                    .toArray(String[]::new);
            assertNoReference(
                    "infrastructure/out/" + own,
                    name -> startsWithAny(name, siblings),
                    "infrastructure/out subfolders must not use each other (ADR-008 D1)");
        }
    }

    @Test
    void portsInSubfoldersMirrorUsecasesSubfolders() throws IOException {
        assertEquals(
                directSubfolders("architecture/ports/in"),
                directSubfolders("architecture/usecases"),
                "ports/in and usecases subfolders must match (ADR-008 D2)");
    }

    @Test
    void portsOutSubfoldersMirrorInfrastructureOutWhenPresent() throws IOException {
        if (!Files.isDirectory(SERVICE_ROOT.resolve("infrastructure/out"))) {
            return;
        }
        assertEquals(
                directSubfolders("architecture/ports/out"),
                directSubfolders("infrastructure/out"),
                "ports/out and infrastructure/out subfolders must match (ADR-008 D2)");
    }

    @Test
    void requireNonNullAppearsOnlyInUseCaseConstructorsWithinArchitecture() throws IOException {
        List<String> violations = new ArrayList<>();
        for (CompilationUnitTree unit : parse("architecture")) {
            new NullCheckScanner().scan(unit, violations);
        }
        assertEquals(List.of(), violations, "requireNonNull is only allowed in use case constructors (ADR-008 D6)");
    }

    private static void assertNoReference(String folder, Predicate<String> forbidden, String rule)
            throws IOException {
        List<String> violations = referencesUnder(folder).stream()
                .filter(reference -> forbidden.test(reference.name()))
                .map(Reference::toString)
                .toList();
        assertEquals(List.of(), violations, rule);
    }

    private static boolean startsWithAny(String name, String... prefixes) {
        return Stream.of(prefixes).anyMatch(name::startsWith);
    }

    private static List<Reference> referencesUnder(String folder) throws IOException {
        List<Reference> references = new ArrayList<>();
        for (CompilationUnitTree unit : parse(folder)) {
            Set<String> names = new TreeSet<>();
            new ReferenceScanner().scan(unit, names);
            names.forEach(name -> references.add(new Reference(relativePath(unit), name)));
        }
        return references;
    }

    private static List<CompilationUnitTree> parse(String folder) throws IOException {
        List<Path> files = javaFilesUnder(SERVICE_ROOT.resolve(folder));
        List<CompilationUnitTree> units = new ArrayList<>();
        if (files.isEmpty()) {
            return units;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var sources = manager.getJavaFileObjectsFromPaths(files);
            var task = (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null, sources);
            task.parse().forEach(units::add);
        }
        return units;
    }

    private static List<Path> javaFilesUnder(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static List<String> directSubfolders(String folder) throws IOException {
        Path directory = SERVICE_ROOT.resolve(folder);
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(directory)) {
            return children.filter(Files::isDirectory)
                    .map(child -> child.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static String relativePath(CompilationUnitTree unit) {
        Path file = Path.of(unit.getSourceFile().getName());
        return SERVICE_ROOT.relativize(file).toString().replace('\\', '/');
    }

    /** Nombre importado o escrito completo en un fichero del servicio. */
    private record Reference(String file, String name) {

        @Override
        public String toString() {
            return file + " -> " + name;
        }
    }

    /** Reúne los imports y los nombres completos del código; el árbol no incluye Javadoc y los literales no casan. */
    private static final class ReferenceScanner extends TreeScanner<Void, Set<String>> {

        private static final Pattern QUALIFIED_NAME =
                Pattern.compile("(?!this\\.|super\\.)([a-z_]\\w*\\.)+[A-Z]\\w*(\\.\\w+)*");

        @Override
        public Void visitPackage(PackageTree node, Set<String> names) {
            return scan(node.getAnnotations(), names);
        }

        @Override
        public Void visitImport(ImportTree node, Set<String> names) {
            names.add(node.getQualifiedIdentifier().toString());
            return null;
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree node, Set<String> names) {
            String name = node.toString();
            if (QUALIFIED_NAME.matcher(name).matches()) {
                names.add(name);
                return null;
            }
            return super.visitMemberSelect(node, names);
        }
    }

    /** Reúne los usos de requireNonNull que están fuera de los constructores de los casos de uso. */
    private static final class NullCheckScanner extends TreePathScanner<Void, List<String>> {

        @Override
        public Void visitMethod(MethodTree node, List<String> violations) {
            return isUseCaseConstructor(node) ? null : super.visitMethod(node, violations);
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree node, List<String> violations) {
            recordNullCheck(node.getIdentifier(), violations);
            return super.visitMemberSelect(node, violations);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, List<String> violations) {
            recordNullCheck(node.getName(), violations);
            return super.visitMemberReference(node, violations);
        }

        @Override
        public Void visitIdentifier(IdentifierTree node, List<String> violations) {
            recordNullCheck(node.getName(), violations);
            return super.visitIdentifier(node, violations);
        }

        @Override
        public Void visitImport(ImportTree node, List<String> violations) {
            return null;
        }

        private boolean isUseCaseConstructor(MethodTree method) {
            CompilationUnitTree unit = getCurrentPath().getCompilationUnit();
            return method.getName().contentEquals("<init>")
                    && relativePath(unit).startsWith("architecture/usecases/")
                    && getCurrentPath().getParentPath().getLeaf() instanceof ClassTree owner
                    && owner.getSimpleName().toString().endsWith("UseCase");
        }

        private void recordNullCheck(Name name, List<String> violations) {
            if (name.toString().startsWith("requireNonNull")) {
                violations.add(relativePath(getCurrentPath().getCompilationUnit()) + " -> " + name);
            }
        }
    }
}
