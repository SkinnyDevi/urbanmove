package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Cola real que, solo en su primera lectura, espera a que todas las instancias hayan leído el mismo relé. */
record FirstReadTogether(RelayQueue queue, CyclicBarrier everyoneHasRead, AtomicBoolean waited)
        implements RelayQueue {

    FirstReadTogether(RelayQueue queue, CyclicBarrier everyoneHasRead) {
        this(queue, everyoneHasRead, new AtomicBoolean());
    }

    @Override
    public List<Incident> findDue(Instant now, int limit) {
        List<Incident> due = queue.findDue(now, limit);
        if (waited.compareAndSet(false, true)) {
            waitForEveryone();
        }
        return due;
    }

    @Override
    public SaveResult save(Incident incident, long expectedVersion) {
        return queue.save(incident, expectedVersion);
    }

    private void waitForEveryone() {
        try {
            everyoneHasRead.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
            throw new AssertionError("Not every instance read the queue", failure);
        }
    }
}
