package com.urbanmove.datamartsbuilder.architecture.ports.out.projection;

import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;

/** Puerto de estado auxiliar persistido para reconstrucción y cruces entre eventos. */
public interface BuilderStateStore {
    Lookup<VehicleTracker> loadVehicle(VehicleId vehicleId);
    void saveVehicle(VehicleTracker tracker);
    Lookup<ReservationRecord> loadReservation(String reservationId);
    void saveReservation(ReservationRecord reservation);
    Lookup<RelocationOrderRecord> loadRelocationOrder(String relocationOrderId);
    void saveRelocationOrder(RelocationOrderRecord order);
    Lookup<UserRoleState> loadUserRole(UserId userId);
    void saveUserRole(UserRoleState userRoleState);
}
