package com.urbanmove.telemetry.domain;

/** Si ya se avisó de la batería baja: evita publicar VehicleBatteryLow en cada lectura. */
public enum BatteryAlert {
    NORMAL,
    LOW_REPORTED
}
