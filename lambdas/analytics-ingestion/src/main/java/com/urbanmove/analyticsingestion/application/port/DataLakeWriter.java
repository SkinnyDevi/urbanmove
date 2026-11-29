package com.urbanmove.analyticsingestion.application.port;

/** Puerto de escritura de líneas JSONL en el Data Lake S3 (raw/, trusted/, curated/). */
public interface DataLakeWriter {
    void writeJsonLine(String key, String jsonLine);
}
