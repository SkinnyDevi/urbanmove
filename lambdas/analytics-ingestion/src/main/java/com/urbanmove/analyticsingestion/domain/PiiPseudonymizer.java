package com.urbanmove.analyticsingestion.domain;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Objects;

/** Estrategia de seudonimización de PII al promover eventos de raw/ a trusted/ (OCP). */
public interface PiiPseudonymizer {
    PseudonymizationResult pseudonymize(EventEnvelope envelope);

    record PseudonymizationResult(ObjectNode payload, boolean piiPseudonymized) {
        public PseudonymizationResult {
            Objects.requireNonNull(payload, "payload");
            payload = payload.deepCopy();
        }
    }
}
