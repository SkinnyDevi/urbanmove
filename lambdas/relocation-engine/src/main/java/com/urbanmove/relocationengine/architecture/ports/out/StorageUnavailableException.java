package com.urbanmove.relocationengine.architecture.ports.out;

/** Raised when an external storage or messaging dependency is transiently unavailable. */
public class StorageUnavailableException extends RuntimeException {

    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public StorageUnavailableException(String message) {
        super(message);
    }
}
