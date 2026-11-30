package com.urbanmove.analyticsingestion.domain;

/** Estrategia de enriquecimiento analítico desde TrustedEvent hacia CuratedRecord (OCP). */
public interface DomainEnrichmentStrategy {
    CuratedRecord enrich(TrustedEvent trustedEvent);
}
