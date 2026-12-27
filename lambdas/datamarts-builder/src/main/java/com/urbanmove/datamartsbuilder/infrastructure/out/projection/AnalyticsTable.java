package com.urbanmove.datamartsbuilder.infrastructure.out.projection;

/** Constantes de esquema de la tabla única DynamoDB urbanmove-analytics (docs/datamarts/README.md §4). */
public final class AnalyticsTable {

    public static final String PK = "pk";
    public static final String SK = "sk";
    public static final String GSI1_NAME = "gsi1";
    public static final String GSI1_PK = "gsi1pk";
    public static final String GSI1_SK = "gsi1sk";
    public static final String EXPIRES_AT = "expiresAt";
    public static final String EVENT_SK = "EVENT";
    public static final String EVENT_ID = "eventId";
    public static final String CORRELATION_ID = "correlationId";
    public static final String PROCESSED_AT = "processedAt";

    public static final String DM_DEMAND_PREFIX = "DM_DEMAND#";
    public static final String DM_DEMAND_HOTSPOTS_PREFIX = "DM_DEMAND#HOTSPOTS#";
    public static final String DM_FLEET_CURRENT = "DM_FLEET#CURRENT";
    public static final String DM_MAINTENANCE_PREFIX = "DM_MAINTENANCE#";
    public static final String DM_OPERATIONS_PREFIX = "DM_OPERATIONS#";
    public static final String DM_RIDES_PREFIX = "DM_RIDES#";
    public static final String DM_RESERVATIONS_PREFIX = "DM_RESERVATIONS#";
    public static final String DM_USERS_PREFIX = "DM_USERS#";
    public static final String DM_USERS_RANKING_PREFIX = "DM_USERS#RANKING#";
    public static final String DM_SUMMARY_PREFIX = "DM_SUMMARY#";

    public static final String VEHICLE_STATE_PREFIX = "VEHICLE_STATE#";
    public static final String RES_STATE_PREFIX = "RES_STATE#";
    public static final String REL_ORDER_PREFIX = "REL_ORDER#";
    public static final String USER_ROLE_PREFIX = "USER_ROLE#";
    public static final String DMB_PROCESSED_PREFIX = "DMB_PROCESSED#";
    public static final String META_LATEST_PERIOD_PREFIX = "META#LATEST_PERIOD#";

    private AnalyticsTable() {
    }

    public static String processedPk(String eventId) {
        return DMB_PROCESSED_PREFIX + eventId;
    }
}
