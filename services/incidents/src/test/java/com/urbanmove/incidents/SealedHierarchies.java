package com.urbanmove.incidents;

import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Nombres de los tipos concretos de una jerarquía sellada, para exigir matrices completas. */
public interface SealedHierarchies {

    static Set<String> concreteTypes(Class<?> root) {
        Set<String> names = new TreeSet<>();
        if (!root.isSealed()) {
            names.add(root.getSimpleName());
            return names;
        }
        Stream.of(root.getPermittedSubclasses()).map(SealedHierarchies::concreteTypes).forEach(names::addAll);
        return names;
    }
}
