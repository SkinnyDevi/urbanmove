package com.urbanmove.incidents.infrastructure.http.reply;

/** Resultado sellado de una llamada HTTP. */
public sealed interface HttpReply
        permits Received, NoReply {

    /** Resumen para los logs, sin el cuerpo. */
    String summary();
}
