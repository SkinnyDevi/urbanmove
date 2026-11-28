package com.urbanmove.acquisitions.application.port;

import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import java.util.Optional;

/** Puerto de lectura de una compra por su id. */
public interface AcquisitionReader {
    Optional<Acquisition> findById(AcquisitionId id);
}
