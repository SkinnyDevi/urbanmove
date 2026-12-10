package com.urbanmove.analytics.architecture.ports.out.persistence;

import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandView;

/** Puerto de salida para consultar las series horarias de `dm_demand`. */
public interface DemandMartReader {

    DemandView findDemand(
            DemandGrain grain,
            ZoneId zoneId,
            VehicleType vehicleType,
            InstantRange range,
            boolean onlyHotspots);
}
