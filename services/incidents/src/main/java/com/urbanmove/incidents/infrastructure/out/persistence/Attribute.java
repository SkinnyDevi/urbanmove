package com.urbanmove.incidents.infrastructure.out.persistence;

/** Atributos de los elementos de la tabla. */
enum Attribute {
    PK("pk"),
    GSI1_PK("gsi1pk"),
    GSI1_SK("gsi1sk"),
    GSI2_PK("gsi2pk"),
    GSI2_SK("gsi2sk"),
    EXPIRES_AT("expiresAt"),

    INCIDENT_ID("incidentId"),
    VEHICLE_ID("vehicleId"),
    VEHICLE_TYPE("vehicleType"),
    ZONE_ID("zoneId"),
    USER_ID("userId"),
    TYPE("type"),
    DESCRIPTION("description"),
    LAT("lat"),
    LON("lon"),
    REPORTED_AT("reportedAt"),
    CORRELATION_ID("correlationId"),

    STATUS("status"),
    VERSION("version"),
    TECHNICIAN_ID("technicianId"),
    STARTED_AT("startedAt"),
    RESOLUTION("resolution"),
    REJECTION_REASON("rejectionReason"),
    CLOSED_AT("closedAt"),

    RELAY_STATE("relayState"),
    RELAY_ATTEMPTS("relayAttempts"),
    RELAY_DUE_AT("relayDueAt"),
    RELAY_LAST_ERROR("relayLastError"),
    MAINTENANCE_ORDER_ID("maintenanceOrderId"),

    FINGERPRINT("fingerprint");

    private final String attributeName;

    Attribute(String attributeName) {
        this.attributeName = attributeName;
    }

    String attributeName() {
        return attributeName;
    }
}
