package com.urbanmove.incidents.architecture;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.params.provider.Arguments;

/** Tabla de transiciones escrita como texto: la cabecera son las operaciones y cada fila, un estado. */
public record TransitionTable(List<String> operations, List<List<String>> rows) {

    public static TransitionTable parse(String text) {
        List<List<String>> lines = text.strip().lines()
                .map(line -> Arrays.asList(line.strip().split("\\s+")))
                .toList();
        return new TransitionTable(lines.getFirst(), lines.subList(1, lines.size()));
    }

    public Set<String> states() {
        Set<String> states = new LinkedHashSet<>();
        rows.forEach(row -> states.add(row.getFirst()));
        return states;
    }

    /** Un caso por celda: estado, operación y resultado esperado. */
    public Stream<Arguments> cells() {
        List<Arguments> cells = new ArrayList<>();
        for (List<String> row : rows) {
            for (int column = 0; column < operations.size(); column++) {
                cells.add(Arguments.of(row.getFirst(), operations.get(column), row.get(column + 1)));
            }
        }
        return cells.stream();
    }

    /** Nombres de los tipos concretos de una jerarquía sellada, para exigir matrices completas. */
    public static Set<String> concreteTypes(Class<?> root) {
        Set<String> names = new TreeSet<>();
        if (!root.isSealed()) {
            names.add(root.getSimpleName());
            return names;
        }
        Stream.of(root.getPermittedSubclasses()).map(TransitionTable::concreteTypes).forEach(names::addAll);
        return names;
    }
}
