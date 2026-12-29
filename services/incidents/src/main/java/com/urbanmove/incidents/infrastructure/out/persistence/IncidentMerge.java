package com.urbanmove.incidents.infrastructure.out.persistence;

import com.urbanmove.incidents.architecture.model.incident.Incident;
import com.urbanmove.incidents.architecture.model.incident.IncidentId;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** Mezcla por fecha de varias particiones, cada una con las incidencias más recientes primero. */
record IncidentMerge(List<Iterator<Incident>> partitions) {

    /** Una incidencia repetida en dos particiones porque cambió de estado sale una vez, con su última versión. */
    List<Incident> first(int count) {
        PriorityQueue<Head> heads = new PriorityQueue<>();
        partitions.forEach(partition -> addNext(partition, heads));
        Map<IncidentId, Incident> merged = new LinkedHashMap<>();
        while (!heads.isEmpty()) {
            Head newest = heads.poll();
            merged.putIfAbsent(newest.incident().report().incidentId(), newest.incident());
            if (merged.size() == count) {
                break;
            }
            addNext(newest.rest(), heads);
        }
        return List.copyOf(merged.values());
    }

    private static void addNext(Iterator<Incident> partition, PriorityQueue<Head> heads) {
        if (partition.hasNext()) {
            heads.add(new Head(partition.next(), partition));
        }
    }

    /** Siguiente incidencia de una partición y las que quedan detrás. */
    private record Head(Incident incident, Iterator<Incident> rest) implements Comparable<Head> {

        private static final Comparator<Head> NEWEST_FIRST =
                Comparator.comparing(Head::position).thenComparing(head -> head.incident().version()).reversed();

        private SortKey position() {
            return SortKey.of(incident.report());
        }

        @Override
        public int compareTo(Head other) {
            return NEWEST_FIRST.compare(this, other);
        }
    }
}
