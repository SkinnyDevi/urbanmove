package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.application.port.AcquisitionReader;
import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import java.util.Objects;

/** Caso de uso: obtener una compra por su id. */
public final class GetAcquisitionUseCase {
    private final AcquisitionReader reader;

    public GetAcquisitionUseCase(AcquisitionReader reader) {
        this.reader = Objects.requireNonNull(reader);
    }

    public Acquisition execute(AcquisitionId id) {
        return reader.findById(id).orElseThrow(() -> new AcquisitionNotFoundException(id));
    }
}
