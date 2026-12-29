package com.urbanmove.incidents.infrastructure.in.scheduling;

import static com.urbanmove.incidents.IncidentSamples.CORRELATION_ID;
import static com.urbanmove.incidents.IncidentSamples.INCIDENT_ID;

import com.urbanmove.incidents.ObservedThread;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayOutcome;
import com.urbanmove.incidents.architecture.ports.in.relay.RelayPendingIncidents;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntPredicate;

/** Caso de uso de prueba: en cada llamada, el guion hace lo que quiera y dice si había un relé vencido. */
final class ScriptedRelays implements RelayPendingIncidents {

    /** Límite pedido e instantes, en nanosegundos, en que empezó y terminó una llamada. */
    record Call(int limit, long start, long end) {
    }

    private final IntPredicate script;
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Call> unread = new LinkedBlockingQueue<>();
    private volatile int started;
    private volatile Thread worker;

    /** `script` recibe el número de la llamada, desde 1. */
    ScriptedRelays(IntPredicate script) {
        this.script = script;
    }

    @Override
    public void execute(int limit, Consumer<RelayOutcome> onOutcome) {
        worker = Thread.currentThread();
        started++;
        long start = System.nanoTime();
        try {
            if (script.test(started)) {
                onOutcome.accept(new RelayOutcome.Skipped(INCIDENT_ID, CORRELATION_ID));
            }
        } finally {
            Call call = new Call(limit, start, System.nanoTime());
            calls.add(call);
            unread.add(call);
        }
    }

    int started() {
        return started;
    }

    /** Espera a que el hilo del planificador no tenga nada que hacer hasta el siguiente barrido. */
    void awaitEndOfSweep() throws InterruptedException {
        await(1);
        new ObservedThread(worker).awaitTimedWait();
    }

    /** Las primeras `count` llamadas, cuando ya han terminado. */
    List<Call> await(int count) throws InterruptedException {
        for (int call = 1; call <= count; call++) {
            if (unread.poll(10, TimeUnit.SECONDS) == null) {
                throw new AssertionError("Expected " + count + " calls but there were only " + calls.size());
            }
        }
        return calls.stream().limit(count).toList();
    }
}
