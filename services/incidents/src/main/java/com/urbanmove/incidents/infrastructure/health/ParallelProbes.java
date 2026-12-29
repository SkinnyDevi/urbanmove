package com.urbanmove.incidents.infrastructure.health;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Comprueba todas las dependencias a la vez, con un tiempo máximo para el conjunto. */
record ParallelProbes(List<DependencyCheck> checks, Duration limit) {

    /** Interrumpe las que no terminan a tiempo, y eso cierra sus conexiones. */
    List<CheckedDependency> run(UUID correlationId) throws InterruptedException {
        List<Callable<ProbeResult>> probes = new ArrayList<>();
        for (DependencyCheck check : checks) {
            probes.add(() -> check.probe(correlationId));
        }
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            return resultsOf(threads.invokeAll(probes, limit.toNanos(), TimeUnit.NANOSECONDS));
        } finally {
            threads.shutdownNow();
        }
    }

    private List<CheckedDependency> resultsOf(List<Future<ProbeResult>> probes) {
        List<CheckedDependency> results = new ArrayList<>();
        for (int position = 0; position < checks.size(); position++) {
            results.add(new CheckedDependency(checks.get(position), resultOf(probes.get(position))));
        }
        return results;
    }

    private ProbeResult resultOf(Future<ProbeResult> probe) {
        return switch (probe.state()) {
            case SUCCESS -> probe.resultNow();
            case FAILED -> new ProbeResult.Down(probe.exceptionNow().toString());
            case CANCELLED, RUNNING -> new ProbeResult.Down("no answer in " + limit.toMillis() + " ms");
        };
    }
}
