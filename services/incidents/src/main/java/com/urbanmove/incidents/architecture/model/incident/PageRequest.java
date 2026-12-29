package com.urbanmove.incidents.architecture.model.incident;

import java.util.Optional;

/** Página pedida: tamaño y cursor opaco de la anterior. */
public record PageRequest(PageLimit limit, Optional<String> cursor) {
}
