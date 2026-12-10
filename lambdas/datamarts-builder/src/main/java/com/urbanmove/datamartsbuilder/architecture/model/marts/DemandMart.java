package com.urbanmove.datamartsbuilder.architecture.model.marts;

import java.time.Instant;
import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

/** Modelo del Data Mart dm_demand (déficit/superávit por zona, ventana UTC y tipo). */
public record DemandMart(
        DemandGrain grain,
        Instant generatedAt,
        DemandThresholds thresholds,
        List<DemandSlot> items) {

    public DemandMart {
        if (grain == null) {
            throw new IllegalArgumentException("grain must not be null");
        }

        if (generatedAt == null) {
            throw new IllegalArgumentException("generatedAt must not be null");
        }

        if (thresholds == null) {
            throw new IllegalArgumentException("thresholds must not be null");
        }

        items = items == null ? List.of() : List.copyOf(items);
    }

    public enum DemandGrain {
        ZONE_HOUR_TYPE,
        ZONE_HOUR
    }

    public enum BalanceStatus {
        DEFICIT,
        BALANCED,
        SURPLUS
    }

    public record DemandThresholds(
            int hotspotMaxAvailable,
            int hotspotMinSignals,
            int surplusMinAvailable) {

        public static final DemandThresholds DEFAULT = new DemandThresholds(3, 10, 6);

        public DemandThresholds {
            if (hotspotMaxAvailable != 3) {
                throw new IllegalArgumentException("hotspotMaxAvailable must be 3");
            }
            if (hotspotMinSignals != 10) {
                throw new IllegalArgumentException("hotspotMinSignals must be 10");
            }
            if (surplusMinAvailable < 4) {
                throw new IllegalArgumentException("surplusMinAvailable must be >= 4");
            }
        }
    }

    public record DemandSlot(
            Instant start,
            Instant end,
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

        public DemandSlot {
            if (start == null || end == null || !end.isAfter(start)) {
                throw new IllegalArgumentException("timeSlot start/end invalid");
            }
            if (zoneId == null) {
                throw new IllegalArgumentException("zoneId must not be null");
            }
            if (availableAtEnd < 0 || demandSignals < 0 || reservationsCount < 0 || directRidesCount < 0) {
                throw new IllegalArgumentException("demand counts must be >= 0");
            }
            if (balanceStatus == null) {
                throw new IllegalArgumentException("balanceStatus must not be null");
            }
            if (deficitAmount != null && deficitAmount < 0) {
                throw new IllegalArgumentException("deficitAmount must be >= 0");
            }
            if (surplusAmount != null && surplusAmount < 0) {
                throw new IllegalArgumentException("surplusAmount must be >= 0");
            }
        }
    }
}
