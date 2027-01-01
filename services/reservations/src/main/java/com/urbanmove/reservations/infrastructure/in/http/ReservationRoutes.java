package com.urbanmove.reservations.infrastructure.in.http;

import com.urbanmove.reservations.infrastructure.in.http.access.HttpRole;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CancelReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.CreateReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ExpireReservationsHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetReservationHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.GetVehicleHoldHandler;
import com.urbanmove.reservations.infrastructure.in.http.endpoint.ListReservationsHandler;
import io.javalin.config.JavalinConfig;

/** Rutas de `reservations`: qué handler atiende cada URL y con qué roles. */
public record ReservationRoutes(
        CreateReservationHandler create,
        ListReservationsHandler list,
        GetReservationHandler get,
        CancelReservationHandler cancel,
        GetVehicleHoldHandler getVehicleHold,
        ExpireReservationsHandler expire) {

    void register(JavalinConfig config) {
        config.routes.post("/reservations", create, HttpRole.HUMAN_USER);
        config.routes.get("/reservations", list, HttpRole.USER, HttpRole.ADMIN);
        config.routes.post("/reservations/expirations", expire, HttpRole.ADMIN);
        config.routes.get(
                "/reservations/vehicles/{vehicleId}/hold",
                getVehicleHold,
                HttpRole.USER,
                HttpRole.MAINTENANCE,
                HttpRole.ADMIN);
        config.routes.get(
                "/reservations/{reservationId}",
                get,
                HttpRole.USER,
                HttpRole.MAINTENANCE,
                HttpRole.ADMIN);
        config.routes.post("/reservations/{reservationId}/cancel", cancel, HttpRole.HUMAN_USER);
    }
}
