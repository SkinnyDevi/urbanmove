package com.urbanmove.reservations.architecture;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.lang.model.element.Modifier;
import javax.tools.ToolProvider;

/** Tipos, métodos y ficheros de un árbol de fuentes, medidos en líneas de código. */
final class SourceTypes {

    /** Un literal (grupo 1) se conserva; un comentario se borra. */
    private static final Pattern LITERAL_OR_COMMENT = Pattern.compile(
            "(\"\"\"(?s:.*?)\"\"\"|\"(?:\\\\.|[^\"\\\\\n])*\"|'(?:\\\\.|[^'\\\\\n])+')|//[^\n]*|/\\*(?s:.*?)\\*/");

    private final List<SourceFile> files = new ArrayList<>();
    private final List<SourceType> types = new ArrayList<>();
    private final List<SourceMethod> methods = new ArrayList<>();

    static SourceTypes parse(Path root) throws IOException {
        SourceTypes sources = new SourceTypes();
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
                Stream<Path> paths = Files.walk(root)) {
            var units = manager.getJavaFileObjectsFromPaths(
                    paths.filter(path -> path.toString().endsWith(".java")).sorted().toList());
            var task = (JavacTask) compiler.getTask(null, manager, null, List.of("-proc:none"), null, units);
            SourcePositions positions = Trees.instance(task).getSourcePositions();
            for (CompilationUnitTree unit : task.parse()) {
                sources.read(root, unit, positions);
            }
        }
        return sources;
    }

    Stream<SourceFile> files() {
        return files.stream();
    }

    Stream<SourceType> types() {
        return types.stream();
    }

    Stream<SourceMethod> methods() {
        return methods.stream();
    }

    Stream<SourceType> subtypesInOtherFiles(SourceType sealed) {
        return types.stream().filter(type -> type.topLevel()
                && !type.file().equals(sealed.file())
                && type.extendsType(sealed.name()));
    }

    private void read(Path root, CompilationUnitTree unit, SourcePositions positions) {
        String file = root.relativize(Path.of(unit.getSourceFile().toUri())).toString().replace('\\', '/');
        String text = textOf(unit);
        files.add(new SourceFile(file, codeLines(text)));
        new TreeScanner<Void, Boolean>() {
            @Override
            public Void visitClass(ClassTree type, Boolean topLevel) {
                types.add(new SourceType(file, type, sourceOf(type), topLevel));
                return super.visitClass(type, false);
            }

            @Override
            public Void visitMethod(MethodTree method, Boolean topLevel) {
                if (method.getBody() != null && positions.getEndPosition(unit, method) > 0) {
                    methods.add(new SourceMethod(
                            file, method.getName().toString(), codeLines(sourceOf(method)), onlyAssigns(method)));
                }
                return super.visitMethod(method, topLevel);
            }

            private String sourceOf(Tree tree) {
                return text.substring(
                        (int) positions.getStartPosition(unit, tree), (int) positions.getEndPosition(unit, tree));
            }
        }.scan(unit, true);
    }

    private static boolean onlyAssigns(MethodTree method) {
        return method.getName().contentEquals("<init>")
                && method.getBody().getStatements().stream()
                        .allMatch(statement -> statement instanceof ExpressionStatementTree expression
                                && expression.getExpression() instanceof AssignmentTree);
    }

    private static String textOf(CompilationUnitTree unit) {
        try {
            return unit.getSourceFile().getCharContent(false).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int codeLines(String source) {
        return (int) LITERAL_OR_COMMENT.matcher(source)
                .replaceAll((MatchResult match) -> match.group(1) == null ? "" : "\"\"")
                .lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("import ") && !line.startsWith("package "))
                .count();
    }

    record SourceFile(String path, int lines) {}

    record SourceMethod(String file, String name, int lines, boolean onlyAssignsFields) {}

    /** Declaración de un tipo, con el texto que ocupa. */
    record SourceType(String file, ClassTree tree, String source, boolean topLevel) {

        String name() {
            return tree.getSimpleName().toString();
        }

        int lines() {
            return codeLines(source);
        }

        boolean isInterface() {
            return tree.getKind() == Tree.Kind.INTERFACE;
        }

        boolean isClass() {
            return tree.getKind() == Tree.Kind.CLASS;
        }

        boolean isRecord() {
            return tree.getKind() == Tree.Kind.RECORD;
        }

        boolean isEmptyRecord() {
            return isRecord() && tree.getMembers().stream().allMatch(SourceType::isComponent);
        }

        boolean isSealedInterface() {
            return isInterface() && tree.getModifiers().getFlags().contains(Modifier.SEALED);
        }

        /** Métodos, constantes o campos propios; los componentes de un record y los tipos anidados no cuentan. */
        boolean hasBody() {
            return tree.getMembers().stream()
                    .anyMatch(member -> !(member instanceof ClassTree) && !(isRecord() && isComponent(member)));
        }

        /** Métodos, campos estáticos o constructores con lógica más allá de asignar/copiar campos. */
        boolean hasBehavior() {
            return tree.getMembers().stream().anyMatch(member -> switch (member) {
                case MethodTree method -> !onlyAssigns(method);
                case VariableTree field -> !isRecord() || field.getModifiers().getFlags().contains(Modifier.STATIC);
                default -> false;
            });
        }

        boolean extendsType(String supertype) {
            Stream<? extends Tree> supertypes = Stream.concat(
                    tree.getImplementsClause().stream(), Stream.ofNullable(tree.getExtendsClause()));
            return supertypes.anyMatch(clause -> clause.toString().replaceAll("<.*", "").equals(supertype));
        }

        Stream<SourceType> nestedSubtypes() {
            return tree.getMembers().stream()
                    .filter(ClassTree.class::isInstance)
                    .map(member -> new SourceType(file, (ClassTree) member, "", false))
                    .filter(member -> member.extendsType(name()));
        }

        private static boolean isComponent(Tree member) {
            return member instanceof VariableTree field
                    && !field.getModifiers().getFlags().contains(Modifier.STATIC);
        }
    }
}
