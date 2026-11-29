package com.urbanmove.analyticsingestion.domain;

/** Los 7 dominios de la capa curated en S3 (AGENTS.md 7.2 y docs/datamarts/README.md). */
public enum AnalyticsDomain {
    USERS("users"),
    RESERVATIONS("reservations"),
    RIDES("rides"),
    FLEET("fleet"),
    MAINTENANCE("maintenance"),
    OPERATIONS("operations"),
    DEMAND("demand");

    private final String slug;

    AnalyticsDomain(String slug) {
        this.slug = slug;
    }

    public String slug() {
        return slug;
    }
}
