package com.urbanmove.rides.infrastructure.out.zones;

import com.urbanmove.rides.architecture.model.ride.ZoneId;
import com.urbanmove.rides.architecture.ports.out.zones.ZonesCatalog;
import com.urbanmove.rides.infrastructure.http.HttpDependencyClient;
import com.urbanmove.rides.infrastructure.http.RequestContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Adaptador HTTP del puerto ZonesCatalog (`GET /zones/{zoneId}`). */
public final class HttpZonesCatalog implements ZonesCatalog {

    private static final Logger log = LoggerFactory.getLogger(HttpZonesCatalog.class);

    private final HttpDependencyClient client;

    public HttpZonesCatalog(
            HttpClient http,
            URI zonesUrl,
            Duration timeout,
            Duration baseDelay,
            Supplier<RequestContext> requestContextSupplier) {
        this.client = new HttpDependencyClient(
                "zones", http, zonesUrl, timeout, baseDelay, requestContextSupplier);
    }

    @Override
    public ZoneLookupResult checkZone(ZoneId zoneId) {
        return switch (client.get("/zones/" + zoneId.value())) {
            case HttpDependencyClient.Result.Unavailable ignored -> new ZoneLookupResult.Unavailable();
            case HttpDependencyClient.Result.Received(int status, String ignored) -> {
                if (status == 200) {
                    yield new ZoneLookupResult.Exists();
                }
                if (status == 404) {
                    yield new ZoneLookupResult.NotFound();
                }
                log.atWarn()
                        .addKeyValue("zoneId", zoneId.value())
                        .addKeyValue("status", status)
                        .log("Zones returned unexpected non-retryable status");
                yield new ZoneLookupResult.Unavailable();
            }
        };
    }
}
