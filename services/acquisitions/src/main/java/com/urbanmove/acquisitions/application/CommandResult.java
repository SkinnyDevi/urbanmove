package com.urbanmove.acquisitions.application;

import com.urbanmove.acquisitions.domain.Acquisition;

/** Resultado de registrar una compra; replayed indica que la clave ya se había usado. */
public record CommandResult(Acquisition acquisition, boolean replayed) {
}
