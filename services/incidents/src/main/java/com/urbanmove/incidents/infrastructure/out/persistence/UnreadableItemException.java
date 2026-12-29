package com.urbanmove.incidents.infrastructure.out.persistence;

/** Un elemento guardado tiene datos desconocidos o incompletos. */
class UnreadableItemException extends RuntimeException {

    private final ItemKey key;

    UnreadableItemException(ItemKey key, RuntimeException cause) {
        super("Cannot read item " + key.value() + ": " + cause.getMessage(), cause);
        this.key = key;
    }

    ItemKey key() {
        return key;
    }
}
