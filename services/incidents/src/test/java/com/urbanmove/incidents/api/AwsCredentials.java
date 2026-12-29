package com.urbanmove.incidents.api;

/** Credenciales `test`, las que admite LocalStack, para el proveedor por defecto del SDK. */
public interface AwsCredentials {

    static void useTestOnes() {
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
    }
}
