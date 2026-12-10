package com.urbanmove.datamartsbuilder.architecture.ports.out.datalake;

import java.util.List;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;

/** Puerto de lectura de eventos validados desde S3 (trusted/ o curated/domain=.../events/). */
public interface TrustedEventSource {
    List<TrustedEvent> readByKeys(List<String> keys);
    List<TrustedEvent> readByPrefix(String prefix);
}
