package com.urbanmove.analyticsingestion.application;

/** Fallo transitorio en S3 o DynamoDB: el mensaje vuelve a SQS para reintento. */
public final class StorageUnavailableException extends RuntimeException {
    public StorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
