package com.urbanmove.rides.architecture.model.ride;

import java.util.Optional;

/** Página pedida: tamaño y cursor opaco de la anterior. */
public record PageRequest(int limit, Optional<String> cursor) {}
