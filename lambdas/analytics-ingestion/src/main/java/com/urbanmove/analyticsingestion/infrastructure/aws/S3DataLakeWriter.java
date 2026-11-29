package com.urbanmove.analyticsingestion.infrastructure.aws;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import com.urbanmove.analyticsingestion.application.StorageUnavailableException;
import com.urbanmove.analyticsingestion.application.port.DataLakeWriter;

/** Adaptador S3 que escribe líneas JSONL en el Data Lake (raw/, trusted/, curated/). */
public final class S3DataLakeWriter implements DataLakeWriter {
    private static final String JSONL_CONTENT_TYPE = "application/x-ndjson";

    private final S3Client s3;
    private final String bucket;

    public S3DataLakeWriter(S3Client s3, String bucket) {
        this.s3 = Objects.requireNonNull(s3, "s3");
        this.bucket = Objects.requireNonNull(bucket, "bucket");
    }

    @Override
    public void writeJsonLine(String key, String jsonLine) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(jsonLine, "jsonLine");
        String content = jsonLine.endsWith("\n") ? jsonLine : jsonLine + "\n";

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(JSONL_CONTENT_TYPE)
                .build();
        try {
            s3.putObject(request, RequestBody.fromString(content, StandardCharsets.UTF_8));
        } catch (SdkException e) {
            throw new StorageUnavailableException("S3 putObject failed for key " + key, e);
        }
    }
}
