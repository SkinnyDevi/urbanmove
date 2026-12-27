package com.urbanmove.analytics.architecture.model.demand;

import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;

/** Métrica horaria de demanda y disponibilidad (`dm_demand`). */
public record DemandSlot(
        InstantRange timeSlot,
        ZoneId zoneId,
        VehicleType vehicleType,
        int availableAtEnd,
        int demandSignals,
        int reservationsCount,
        int directRidesCount,
        boolean hotspot,
        BalanceStatus balanceStatus,
        Integer deficitAmount,
        Integer surplusAmount) {
}
