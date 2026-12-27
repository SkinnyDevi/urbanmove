package com.urbanmove.datamartsbuilder.architecture.ports.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;

/** Puerto de proyección de los 7 Data Marts y el resumen ejecutivo en DynamoDB urbanmove-analytics. */
public interface AnalyticsMartStore {
    void saveDemand(DemandMart mart);
    void saveFleet(FleetMart mart);
    void saveMaintenance(MaintenanceMart mart);
    void saveOperations(OperationsMart mart);
    void saveRides(RidesMart mart);
    void saveReservations(ReservationsMart mart);
    void saveUsers(UsersMart mart);
    void saveSummary(SummarySnapshot snapshot);
    void saveLatestPeriod(PeriodKey periodKey);
}
