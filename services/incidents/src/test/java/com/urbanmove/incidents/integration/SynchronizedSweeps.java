package com.urbanmove.incidents.integration;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.ports.out.persistence.RelayQueue;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Cola real que no deja seguir a ninguna instancia hasta que todas han leído los mismos relés vencidos. */
record SynchronizedSweeps(RelayQueue queue, CyclicBarrier everyoneHasRead) implements RelayQueue {

    @Override
    public List<Incident> findDue(Instant now, int limit) {
        List<Incident> due = queue.findDue(now, limit);
        try {
            everyoneHasRead.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
            throw new AssertionError("Not every instance read the queue", failure);
        }
        return due;
    }

    @Override
    public SaveResult save(Incident incident, long expectedVersion) {
        return queue.save(incident, expectedVersion);
    }
}
