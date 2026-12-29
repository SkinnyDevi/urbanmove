package com.urbanmove.incidents.infrastructure.http;

import java.net.URI;

/** Dirección base de otro servicio, con o sin barra final. */
public record ServiceUrl(URI base) {

    public URI at(String pathAndQuery) {
        return URI.create(base.toString().replaceAll("/+$", "") + pathAndQuery);
    }
}
