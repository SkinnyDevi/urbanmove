package com.urbanmove.incidents.architecture.model.incident;

import com.urbanmove.incidents.architecture.model.parse.Invalid;
import com.urbanmove.incidents.architecture.model.parse.ParseResult;
import com.urbanmove.incidents.architecture.model.parse.Valid;
import java.util.Optional;

/** Coordenadas aproximadas de la incidencia, en grados. */
public record Location(double lat, double lon) {

    private static final double MAX_LAT = 90;
    private static final double MAX_LON = 180;

    public Location {
        violation(lat, lon).ifPresent(reason -> {
            throw new IllegalArgumentException("Invalid location: " + reason);
        });
    }

    public static ParseResult<Location> parse(double lat, double lon) {
        return violation(lat, lon)
                .<ParseResult<Location>>map(Invalid::new)
                .orElseGet(() -> new Valid<>(new Location(lat, lon)));
    }

    private static Optional<String> violation(double lat, double lon) {
        if (!(Math.abs(lat) <= MAX_LAT)) {
            return Optional.of("lat must be between -90 and 90");
        }
        if (!(Math.abs(lon) <= MAX_LON)) {
            return Optional.of("lon must be between -180 and 180");
        }
        return Optional.empty();
    }
}
