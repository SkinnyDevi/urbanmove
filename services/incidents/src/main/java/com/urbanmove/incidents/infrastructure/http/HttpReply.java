package com.urbanmove.incidents.infrastructure.http;

/** Resultado sellado de una llamada HTTP. */
public sealed interface HttpReply {

    /** Resumen para los logs, sin el cuerpo. */
    String summary();

    /** Respuesta completa. */
    record Received(int status, String body) implements HttpReply {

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

    /** No llegó una respuesta completa a tiempo. */
    record NoReply(String reason) implements HttpReply {

        @Override
        public String summary() {
            return reason;
        }
    }
}
