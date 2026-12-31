package com.urbanmove.incidents.infrastructure.http.reply;

/** Respuesta completa. */
public record Received(int status, String body) implements HttpReply {

    private static final int REQUEST_TIMEOUT = 408;
    private static final int TOO_MANY_REQUESTS = 429;
    private static final int FIRST_SERVER_ERROR = 500;

    public boolean isRequestTimeout() {
        return status == REQUEST_TIMEOUT;
    }

    public boolean isOverload() {
        return status == TOO_MANY_REQUESTS;
    }

    public boolean isServerError() {
        return status >= FIRST_SERVER_ERROR;
    }

    @Override
    public String summary() {
        return "HTTP " + status;
    }
}
