package com.urbanmove.datamartsbuilder.architecture.ports.out;

/** Excepción de infraestructura cuando S3 o DynamoDB no están disponibles de forma transitoria. */
public class StorageUnavailableException extends RuntimeException {

    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
