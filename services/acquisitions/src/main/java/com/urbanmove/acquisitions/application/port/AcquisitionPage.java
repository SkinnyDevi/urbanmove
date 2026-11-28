package com.urbanmove.acquisitions.application.port;

import com.urbanmove.acquisitions.domain.Acquisition;
import java.util.List;

/** Página de compras con el cursor de la siguiente. */
public record AcquisitionPage(List<Acquisition> items, String nextCursor) {
    public static final int MAX_LIMIT = 200;
    public static final int DEFAULT_LIMIT = 50;

    public AcquisitionPage {
        items = List.copyOf(items);
    }
}
