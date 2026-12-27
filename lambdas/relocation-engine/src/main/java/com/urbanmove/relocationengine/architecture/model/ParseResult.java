package com.urbanmove.relocationengine.architecture.model;

/** Sealed result of parsing and validating a domain value object. */
public sealed interface ParseResult<T> permits ParseResult.Valid, ParseResult.Invalid {

    /** Valid value produced after passing all domain rules. */
    record Valid<T>(T value) implements ParseResult<T> {
    }

    /** Validation failure carrying a descriptive reason. */
    record Invalid<T>(String reason) implements ParseResult<T> {
    }
}
