package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.domain.AcquisitionId;

/** La compra pedida no existe. */
public final class AcquisitionNotFoundException extends RuntimeException {
    public AcquisitionNotFoundException(AcquisitionId id) {
        super("Acquisition not found: " + id.value());
    }
}
