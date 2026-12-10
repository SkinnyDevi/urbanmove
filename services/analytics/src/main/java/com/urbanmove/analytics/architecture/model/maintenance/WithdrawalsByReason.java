package com.urbanmove.analytics.architecture.model.maintenance;

/** Conteo de retiradas por motivo oficial de mantenimiento. */
public record WithdrawalsByReason(
        int lowBattery,
        int breakdown,
        int excessUsage,
        int inspection,
        int vandalism) {
}
