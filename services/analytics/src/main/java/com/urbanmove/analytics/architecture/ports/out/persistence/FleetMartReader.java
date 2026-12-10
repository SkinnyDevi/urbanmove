package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.fleet.FleetView;

/** Puerto de salida para consultar la instantánea actual de `dm_fleet`. */
public interface FleetMartReader {

    FleetView findFleet(ZoneId zoneId, VehicleType vehicleType);
}
