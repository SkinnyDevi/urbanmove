package com.urbanmove.incidents.infrastructure.in.http.answer;

import java.util.Map;

/** Respuesta de la API antes de escribirla. */
public sealed interface Answer permits Resource, ApiProblem {

    /** Cabeceras propias de esta respuesta, aparte de las que llevan todas. */
    Map<String, String> headers();
}
