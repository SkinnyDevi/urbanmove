package com.urbanmove.profiles.architecture.model.profile;

/** Campo de una actualización parcial: sin cambios, borrado explícito o nuevo valor. */
public sealed interface PatchField<T> permits PatchField.Unchanged, PatchField.Clear, PatchField.Set {

    /** Campo modificable que no admite borrado explícito (`null`). */
    sealed interface NonNull<T> permits Unchanged, Set {
    }

    /** Campo ausente en la petición: se mantiene el valor actual. */
    record Unchanged<T>() implements PatchField<T>, NonNull<T> {
    }

    /** Campo con valor nulo explícito: borra el valor actual. */
    record Clear<T>() implements PatchField<T> {
    }

    /** Campo con valor explícito: sustituye el valor actual. */
    record Set<T>(T value) implements PatchField<T>, NonNull<T> {
    }

    static <T> Unchanged<T> unchanged() {
        return new Unchanged<>();
    }

    static <T> Clear<T> clear() {
        return new Clear<>();
    }

    static <T> Set<T> set(T value) {
        return new Set<>(value);
    }
}
