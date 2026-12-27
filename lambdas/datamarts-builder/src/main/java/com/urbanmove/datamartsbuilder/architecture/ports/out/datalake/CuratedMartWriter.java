package com.urbanmove.datamartsbuilder.architecture.ports.out.datalake;

import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;

/** Puerto de escritura de los 7 Data Marts agregados en S3 curated/. */
public interface CuratedMartWriter {
    void writeDemand(DemandMart mart);
    void writeFleet(FleetMart mart);
    void writeMaintenance(MaintenanceMart mart);
    void writeOperations(OperationsMart mart);
    void writeRides(RidesMart mart);
    void writeReservations(ReservationsMart mart);
    void writeUsers(UsersMart mart);
}
