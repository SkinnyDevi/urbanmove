package com.urbanmove.relocationengine.architecture.ports.out.events;

import com.urbanmove.relocationengine.architecture.model.relocation.DemandHotspotEvent;

/** Outbound port for publishing {@code DemandHotspotDetected} events to the domain event bus. */
public interface HotspotEventPublisher {

    /** Publishes the given event envelope to downstream subscribers. */
    void publish(DemandHotspotEvent event);
}
