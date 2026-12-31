package com.urbanmove.incidents.infrastructure.http.reply;

/** No llegó una respuesta completa a tiempo. */
public record NoReply(String reason) implements HttpReply {

    @Override
    public String summary() {
        return reason;
    }
}
