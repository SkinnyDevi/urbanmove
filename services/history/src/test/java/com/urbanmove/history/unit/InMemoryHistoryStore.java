package com.urbanmove.history.unit;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.urbanmove.history.application.DuplicateEventException;
import com.urbanmove.history.application.port.HistoryEventReader;
import com.urbanmove.history.application.port.HistoryEventWriter;
import com.urbanmove.history.application.port.HistoryPage;
import com.urbanmove.history.application.port.HistoryQuery;
import com.urbanmove.history.application.port.ProcessedEvents;
import com.urbanmove.history.domain.HistoryEvent;
import com.urbanmove.history.domain.UserId;
import com.urbanmove.history.domain.VehicleId;

/** Almacén en memoria con la misma semántica transaccional e índices que DynamoHistoryRepository. */
final class InMemoryHistoryStore implements HistoryEventReader, HistoryEventWriter, ProcessedEvents {
    private static final Comparator<HistoryEvent> REVERSE_CHRONO =
            Comparator.comparing(HistoryEvent::timestamp).reversed()
                    .thenComparing(e -> e.eventId().toString(), Comparator.reverseOrder());

    final Set<UUID> processed = new HashSet<>();
    private final Map<UUID, HistoryEvent> global = new LinkedHashMap<>();
    private final Map<VehicleId, List<HistoryEvent>> byVehicle = new HashMap<>();
    private final Map<UserId, List<HistoryEvent>> byUser = new HashMap<>();

    @Override
    public synchronized boolean isProcessed(UUID eventId) {
        return processed.contains(eventId);
    }

    @Override
    public synchronized void record(HistoryEvent event) {
        if (!processed.add(event.eventId())) 
            throw new DuplicateEventException(event.eventId());
        
        global.put(event.eventId(), event);
        if (event.indexedVehicleIds() != null) 
            for (VehicleId vehicleId : event.indexedVehicleIds()) 
                byVehicle.computeIfAbsent(vehicleId, k -> new ArrayList<>()).add(event);
            
        if (event.userId() != null) 
            byUser.computeIfAbsent(event.userId(), k -> new ArrayList<>()).add(event);
        
    }

    @Override
    public synchronized HistoryPage search(HistoryQuery query) {
        return paginate(global.values().stream().sorted(REVERSE_CHRONO).toList(), query);
    }

    @Override
    public synchronized HistoryPage searchByVehicle(VehicleId vehicleId, HistoryQuery query) {
        List<HistoryEvent> events = byVehicle.getOrDefault(vehicleId, List.of()).stream()
                .sorted(REVERSE_CHRONO)
                .toList();

        return paginate(events, query);
    }

    @Override
    public synchronized HistoryPage searchByUser(UserId userId, HistoryQuery query) {
        List<HistoryEvent> events = byUser.getOrDefault(userId, List.of()).stream()
                .sorted(REVERSE_CHRONO)
                .toList();

        return paginate(events, query);
    }

    @Override
    public synchronized boolean existsForVehicle(VehicleId vehicleId) {
        List<HistoryEvent> events = byVehicle.get(vehicleId);
        return events != null && !events.isEmpty();
    }

    @Override
    public synchronized boolean existsForUser(UserId userId) {
        List<HistoryEvent> events = byUser.get(userId);
        return events != null && !events.isEmpty();
    }

    private static HistoryPage paginate(List<HistoryEvent> sorted, HistoryQuery query) {
        String afterKey = decodeCursor(query.cursor());
        List<HistoryEvent> filtered = sorted.stream()
                .filter(e -> afterKey == null || sortKey(e).compareTo(afterKey) < 0)
                .filter(e -> query.userId() == null || query.userId().equals(e.userId()))
                .filter(e -> query.vehicleId() == null
                        || query.vehicleId().equals(e.vehicleId())
                        || (e.indexedVehicleIds() != null && e.indexedVehicleIds().contains(query.vehicleId())))
                .filter(e -> query.zoneId() == null
                        || (e.zoneRef() != null && e.zoneRef().isPresent() && query.zoneId().value().equals(e.zoneRef().asNullableValue())))
                .filter(e -> query.eventType() == null || query.eventType() == e.eventType())
                .filter(e -> query.correlationId() == null || query.correlationId().equals(e.correlationId()))
                .filter(e -> query.from() == null || !e.timestamp().isBefore(query.from()))
                .filter(e -> query.to() == null || !e.timestamp().isAfter(query.to()))
                .toList();

        boolean hasMore = filtered.size() > query.limit();
        List<HistoryEvent> page = hasMore ? filtered.subList(0, query.limit()) : filtered;
        String nextCursor = hasMore ? encodeCursor(sortKey(page.get(page.size() - 1))) : null;
        return new HistoryPage(List.copyOf(page), nextCursor);
    }

    private static String sortKey(HistoryEvent e) {
        return e.timestamp().toString() + "#" + e.eventId();
    }

    private static String encodeCursor(String key) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) 
            return null;
        
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.contains("#")) 
                throw new IllegalArgumentException("Invalid cursor");
            
            return decoded;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cursor", e);
        }
    }
}
