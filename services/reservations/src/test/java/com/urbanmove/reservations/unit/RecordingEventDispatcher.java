package com.urbanmove.reservations.unit;

import com.urbanmove.reservations.architecture.ports.out.events.EventDispatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fake en memoria de `EventDispatcher` que registra los eventos despachados tras commit. */
public final class RecordingEventDispatcher implements EventDispatcher {

    private final List<OutgoingEvent> dispatched = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void dispatch(List<OutgoingEvent> events) {
        dispatched.addAll(events);
    }

    public List<OutgoingEvent> dispatched() {
        return List.copyOf(dispatched);
    }

    public void clear() {
        dispatched.clear();
    }
}
