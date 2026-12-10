package com.urbanmove.datamartsbuilder.infrastructure.out.datalake;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import software.amazon.awssdk.services.s3.S3Client;

import java.util.List;
import java.util.Objects;

/** Adaptador S3 para lectura de eventos JSONL desde trusted/ y curated/.../events/. */
public final class S3TrustedEventSource implements TrustedEventSource {

    private final S3Client s3;
    private final String bucket;
    private final ObjectMapper json;

    public S3TrustedEventSource(S3Client s3, String bucket, ObjectMapper json) {
        this.s3 = Objects.requireNonNull(s3, "s3");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public List<TrustedEvent> readByKeys(List<String> keys) {
        Objects.requireNonNull(keys, "keys");
        // Implementación completa de streaming JSONL en Fase 1 - 2.2.
        return List.of();
    }

    @Override
    public List<TrustedEvent> readByPrefix(String prefix) {
        Objects.requireNonNull(prefix, "prefix");
        // Implementación completa de listado y streaming JSONL en Fase 1 - 2.2.
        return List.of();
    }
}
