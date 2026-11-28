package com.urbanmove.acquisitions.application.port;

/** Puerto del listado de compras, las más recientes primero. */
public interface AcquisitionSearch {
    AcquisitionPage search(int limit, String cursor);
}
