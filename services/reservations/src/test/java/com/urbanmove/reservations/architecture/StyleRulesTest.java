package com.urbanmove.reservations.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.urbanmove.reservations.architecture.SourceTypes.SourceMethod;
import com.urbanmove.reservations.architecture.SourceTypes.SourceType;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Límites duros de tamaño y forma (docs/convenciones.md §4.1). Cuentan solo líneas de código. */
final class StyleRulesTest {

    private static final int INTERFACE_LINES = 50;
    private static final int ARCHITECTURE_TYPE_LINES = 120;
    private static final int INFRASTRUCTURE_FILE_LINES = 200;
    private static final int ARCHITECTURE_METHOD_LINES = 30;
    private static final int INFRASTRUCTURE_METHOD_LINES = 35;

    private static SourceTypes sources;

    @BeforeAll
    static void parseSources() throws IOException {
        sources = SourceTypes.parse(Path.of("src/main/java/com/urbanmove/reservations").toAbsolutePath());
    }

    @Test
    void interfacesStayShort() {
        assertNone(sources.types()
                .filter(type -> type.isInterface() && type.lines() > INTERFACE_LINES)
                .map(type -> type.name() + " has " + type.lines() + " lines"));
    }

    @Test
    void architectureTypesStayShort() {
        assertNone(sources.types()
                .filter(type -> type.file().startsWith("architecture/") && type.topLevel())
                .filter(type -> type.lines() > ARCHITECTURE_TYPE_LINES)
                .map(type -> type.name() + " has " + type.lines() + " lines"));
    }

    @Test
    void infrastructureFilesStayShort() {
        assertNone(sources.files()
                .filter(file -> file.path().startsWith("infrastructure/"))
                .filter(file -> file.lines() > INFRASTRUCTURE_FILE_LINES)
                .map(file -> file.path() + " has " + file.lines() + " lines"));
    }

    @Test
    void methodsStayShort() {
        assertNone(sources.methods()
                .filter(method -> !method.onlyAssignsFields())
                .filter(method -> method.lines() > limitOf(method))
                .map(method -> method.file() + " " + method.name() + " has " + method.lines() + " lines"));
    }

    @Test
    void sealedSubtypesWithABodyLiveInTheirOwnFiles() {
        assertNone(sources.types()
                .filter(SourceType::isSealedInterface)
                .filter(sealed -> sealed.nestedSubtypes().anyMatch(SourceType::hasBody)
                        || (sealed.nestedSubtypes().findAny().isPresent()
                                && sources.subtypesInOtherFiles(sealed).anyMatch(SourceType::hasBody)))
                .map(SourceType::name));
    }

    @Test
    void nestedClassesAndBehavioralRecordsLiveInTheirOwnFiles() {
        assertNone(sources.types()
                .filter(type -> !type.topLevel() && (type.isClass() || (type.isRecord() && type.hasBehavior())))
                .map(type -> type.file() + " " + type.name()));
    }

    @Test
    void emptyRecordsCloseOnTheSameLine() {
        assertNone(sources.types()
                .filter(type -> type.isEmptyRecord() && !type.source().endsWith("{}"))
                .map(type -> type.file() + " " + type.name()));
    }

    private static int limitOf(SourceMethod method) {
        return method.file().startsWith("architecture/") ? ARCHITECTURE_METHOD_LINES : INFRASTRUCTURE_METHOD_LINES;
    }

    private static void assertNone(Stream<String> violations) {
        assertEquals(List.of(), violations.toList());
    }
}
