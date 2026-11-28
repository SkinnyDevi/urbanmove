package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.application.port.AcquisitionPage;
import com.urbanmove.acquisitions.application.port.AcquisitionSearch;
import java.util.Objects;

/** Caso de uso: compras registradas, las más recientes primero. */
public final class ListAcquisitionsUseCase {
    private final AcquisitionSearch search;

    public ListAcquisitionsUseCase(AcquisitionSearch search) {
        this.search = Objects.requireNonNull(search);
    }

    public AcquisitionPage execute(int limit, String cursor) {
        if (limit < 1 || limit > AcquisitionPage.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + AcquisitionPage.MAX_LIMIT);
        }
        return search.search(limit, cursor);
    }
}
