package com.urbanmove.incidents.unit;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Acciones de otros procesos que se cuelan, una a una, en un punto concreto del almacén. */
public class Rivals {

    private final Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();

    public void add(Runnable rival) {
        waiting.add(rival);
    }

    public void runNext() {
        Runnable rival = waiting.poll();
        if (rival != null) {
            rival.run();
        }
    }
}
