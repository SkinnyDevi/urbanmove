package com.urbanmove.telemetry.application;

import com.urbanmove.telemetry.application.port.TelemetryPage;
import com.urbanmove.telemetry.application.port.TelemetryQuery;
import com.urbanmove.telemetry.application.port.TelemetrySearch;
import java.util.Objects;

/** Caso de uso: vehículos de una zona, los de menos batería primero. */
public final class ListTelemetryUseCase {
    private final TelemetrySearch search;

    public ListTelemetryUseCase(TelemetrySearch search) {
        this.search = Objects.requireNonNull(search);
    }

    public TelemetryPage execute(TelemetryQuery query) {
        return search.search(query);
    }
}
