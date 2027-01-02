package com.urbanmove.incidents.infrastructure.health;

import com.urbanmove.incidents.infrastructure.http.CorrelationHeader;
import com.urbanmove.incidents.infrastructure.http.ServiceUrl;
import com.urbanmove.incidents.infrastructure.http.TimedHttpClient;
import com.urbanmove.incidents.infrastructure.http.reply.HttpReply;
import com.urbanmove.incidents.infrastructure.http.reply.Received;
import java.net.http.HttpRequest;
import java.util.UUID;

/** Otro servicio contesta 200 en su `/health`; sin él, este sigue funcionando. */
public record HttpServiceHealthCheck(String name, TimedHttpClient http, ServiceUrl url) implements HealthCheck {

    private static final int OK = 200;

    @Override
    public boolean critical() {
        return false;
    }

    @Override
    public ProbeResult probe(UUID correlationId) {
        HttpRequest request = HttpRequest.newBuilder(url.at("/health"))
                .header(CorrelationHeader.NAME, correlationId.toString())
                .build();
        HttpReply reply = http.send(request);
        return reply instanceof Received(var status, var ignored) && status == OK
                ? new ProbeResult.Up()
                : new ProbeResult.Down(reply.summary());
    }
}
