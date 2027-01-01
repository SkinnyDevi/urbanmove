package com.urbanmove.reservations.architecture.ports.out.persistence.expiration;

import com.urbanmove.reservations.architecture.model.reservation.lifecycle.ActiveReservation;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Puerto de salida de lectura de las reservas `ACTIVE` ya vencidas, de la más antigua a la más reciente. */
public interface ExpirationCandidates {

    CandidatePage findExpiredActiveCandidates(
            Instant upToInclusive, int pageLimit, Optional<String> continuationToken);

    /** Página de candidatos con el testigo de la siguiente. */
    record CandidatePage(List<ActiveReservation> candidates, Optional<String> nextToken) {

        public CandidatePage {
            candidates = List.copyOf(candidates);
        }
    }
}
