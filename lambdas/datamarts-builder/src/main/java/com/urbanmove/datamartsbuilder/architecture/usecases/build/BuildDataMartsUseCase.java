package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.FleetMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.MaintenanceMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.ReservationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.RidesMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.SummarySnapshot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.UsersMart;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.ReservationRecord;
import com.urbanmove.datamartsbuilder.architecture.model.state.UserRoleState;
import com.urbanmove.datamartsbuilder.architecture.model.state.VehicleTracker;
import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.architecture.ports.out.Lookup;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.CuratedMartWriter;
import com.urbanmove.datamartsbuilder.architecture.ports.out.datalake.TrustedEventSource;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.AnalyticsMartStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.BuilderStateStore;
import com.urbanmove.datamartsbuilder.architecture.ports.out.projection.ProcessedEventStore;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Caso de uso principal de construcción y materialización de los 7 Data Marts. */
public final class BuildDataMartsUseCase implements BuildDataMarts {

    private final TrustedEventSource trustedEventSource;
    private final CuratedMartWriter curatedMartWriter;
    private final AnalyticsMartStore analyticsMartStore;
    private final BuilderStateStore builderStateStore;
    private final ProcessedEventStore processedEventStore;
    private final Clock clock;

    private final DemandMartAggregator demandAggregator = new DemandMartAggregator();
    private final FleetMartAggregator fleetAggregator = new FleetMartAggregator();
    private final MaintenanceMartAggregator maintenanceAggregator = new MaintenanceMartAggregator();
    private final OperationsMartAggregator operationsAggregator = new OperationsMartAggregator();
    private final RidesMartAggregator ridesAggregator = new RidesMartAggregator();
    private final ReservationsMartAggregator reservationsAggregator = new ReservationsMartAggregator();
    private final UsersMartAggregator usersAggregator = new UsersMartAggregator();
    private final SummarySnapshotBuilder summaryBuilder = new SummarySnapshotBuilder();

    public BuildDataMartsUseCase(
            TrustedEventSource trustedEventSource,
            CuratedMartWriter curatedMartWriter,
            AnalyticsMartStore analyticsMartStore,
            BuilderStateStore builderStateStore,
            ProcessedEventStore processedEventStore) {
        this(
                trustedEventSource,
                curatedMartWriter,
                analyticsMartStore,
                builderStateStore,
                processedEventStore,
                Clock.systemUTC());
    }

    public BuildDataMartsUseCase(
            TrustedEventSource trustedEventSource,
            CuratedMartWriter curatedMartWriter,
            AnalyticsMartStore analyticsMartStore,
            BuilderStateStore builderStateStore,
            ProcessedEventStore processedEventStore,
            Clock clock) {
        this.trustedEventSource = Objects.requireNonNull(trustedEventSource, "trustedEventSource");
        this.curatedMartWriter = Objects.requireNonNull(curatedMartWriter, "curatedMartWriter");
        this.analyticsMartStore = Objects.requireNonNull(analyticsMartStore, "analyticsMartStore");
        this.builderStateStore = Objects.requireNonNull(builderStateStore, "builderStateStore");
        this.processedEventStore = Objects.requireNonNull(processedEventStore, "processedEventStore");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result execute(Command command) {
        return switch (command) {
            case Command.IncrementalFromKeys incremental -> executeIncremental(incremental);
            case Command.RebuildFromPrefix rebuild -> executeRebuild(rebuild);
        };
    }

    private Result executeIncremental(Command.IncrementalFromKeys command) {
        List<TrustedEvent> loaded = trustedEventSource.readByKeys(command.objectKeys());
        List<TrustedEvent> sorted = EventOrdering.sort(loaded);

        Set<String> seenInBatch = new HashSet<>();
        List<TrustedEvent> uniqueEvents = new ArrayList<>();
        int duplicatesIgnored = 0;
        Instant processedAt = clock.instant();

        for (TrustedEvent event : sorted) {
            if (!seenInBatch.add(event.eventId())) {
                duplicatesIgnored++;
                continue;
            }
            if (!processedEventStore.markIfNew(event.eventId(), event.correlationId(), processedAt)) {
                duplicatesIgnored++;
                continue;
            }
            uniqueEvents.add(event);
        }

        return materialize(uniqueEvents, true, loaded.size(), duplicatesIgnored);
    }

    private Result executeRebuild(Command.RebuildFromPrefix command) {
        List<TrustedEvent> loaded = trustedEventSource.readByPrefix(command.prefix());
        List<TrustedEvent> sorted = EventOrdering.sort(loaded);

        Set<String> seenInBatch = new HashSet<>();
        List<TrustedEvent> uniqueEvents = new ArrayList<>();
        int duplicatesIgnored = 0;

        for (TrustedEvent event : sorted) {
            if (!seenInBatch.add(event.eventId())) {
                duplicatesIgnored++;
                continue;
            }
            uniqueEvents.add(event);
        }

        return materialize(uniqueEvents, false, loaded.size(), duplicatesIgnored);
    }

    private Result materialize(
            List<TrustedEvent> uniqueEvents,
            boolean loadExistingState,
            int eventsRead,
            int duplicatesIgnored) {
        if (uniqueEvents.isEmpty()) {
            return new Result(eventsRead, 0, duplicatesIgnored, 0);
        }

        Map<VehicleId, VehicleTracker> initialVehicles = new LinkedHashMap<>();
        Map<String, ReservationRecord> reservations = new LinkedHashMap<>();
        Map<String, RelocationOrderRecord> orders = new LinkedHashMap<>();
        Map<UserId, UserRoleState> userRoles = new LinkedHashMap<>();

        if (loadExistingState) {
            seedExistingState(uniqueEvents, initialVehicles, reservations, orders, userRoles);
        }

        Map<VehicleId, VehicleTracker> finalFleet = new LinkedHashMap<>(initialVehicles);
        for (TrustedEvent event : uniqueEvents) {
            FleetStateReplayer.apply(finalFleet, event);
        }

        Instant generatedAt = clock.instant();
        Instant snapshotAt = uniqueEvents.getLast().timestamp();

        DemandMartAggregator.DemandPair demandPair = demandAggregator.aggregate(
                uniqueEvents, initialVehicles, generatedAt);
        FleetMart fleetMart = fleetAggregator.aggregate(finalFleet, snapshotAt, generatedAt);
        List<MaintenanceMart> maintenanceMarts = maintenanceAggregator.aggregate(
                uniqueEvents, finalFleet, generatedAt);
        List<OperationsMart> operationsMarts = operationsAggregator.aggregate(
                uniqueEvents, orders, generatedAt);
        List<RidesMart> ridesMarts = ridesAggregator.aggregate(uniqueEvents, generatedAt);
        List<ReservationsMart> reservationsMarts = reservationsAggregator.aggregate(
                uniqueEvents, reservations, generatedAt);
        List<UsersMart> usersMarts = usersAggregator.aggregate(uniqueEvents, userRoles, generatedAt);

        List<SummarySnapshot> summaries = summaryBuilder.buildAll(
                fleetMart,
                demandPair.byType(),
                usersMarts,
                reservationsMarts,
                ridesMarts,
                maintenanceMarts,
                operationsMarts,
                generatedAt);

        persistAuxiliaryState(finalFleet, reservations, orders, userRoles);

        int martsWritten = 0;
        curatedMartWriter.writeDemand(demandPair.byType());
        analyticsMartStore.saveDemand(demandPair.byType());
        martsWritten++;

        curatedMartWriter.writeDemand(demandPair.zoneHourRollup());
        analyticsMartStore.saveDemand(demandPair.zoneHourRollup());
        martsWritten++;

        curatedMartWriter.writeFleet(fleetMart);
        analyticsMartStore.saveFleet(fleetMart);
        martsWritten++;

        martsWritten = materializeMarts(
                martsWritten,
                maintenanceMarts,
                operationsMarts,
                ridesMarts,
                reservationsMarts,
                usersMarts);

        Map<PeriodType, PeriodKey> latestByType = new EnumMap<>(PeriodType.class);
        for (SummarySnapshot snapshot : summaries) {
            analyticsMartStore.saveSummary(snapshot);
            PeriodKey pk = snapshot.periodKey();
            latestByType.merge(
                    pk.periodType(),
                    pk,
                    (existing, candidate) -> candidate.period().compareTo(existing.period()) > 0 ? candidate : existing);
        }
        for (PeriodKey latest : latestByType.values()) {
            analyticsMartStore.saveLatestPeriod(latest);
        }

        return new Result(eventsRead, uniqueEvents.size(), duplicatesIgnored, martsWritten);
    }

    private int materializeMarts(
            int martsWritten,
            List<MaintenanceMart> maintenanceMarts,
            List<OperationsMart> operationsMarts,
            List<RidesMart> ridesMarts,
            List<ReservationsMart> reservationsMarts,
            List<UsersMart> usersMarts) {
        for (MaintenanceMart mart : maintenanceMarts) {
            materializeMaintenanceMart(mart);
            martsWritten++;
        }
        for (OperationsMart mart : operationsMarts) {
            materializeOperationsMart(mart);
            martsWritten++;
        }
        for (RidesMart mart : ridesMarts) {
            materializeRidesMart(mart);
            martsWritten++;
        }
        for (ReservationsMart mart : reservationsMarts) {
            materializeReservationsMart(mart);
            martsWritten++;
        }
        for (UsersMart mart : usersMarts) {
            materializeUsersMart(mart);
            martsWritten++;
        }
        return martsWritten;
    }

    private void materializeMaintenanceMart(MaintenanceMart mart) {
        curatedMartWriter.writeMaintenance(mart);
        analyticsMartStore.saveMaintenance(mart);
    }

    private void materializeOperationsMart(OperationsMart mart) {
        curatedMartWriter.writeOperations(mart);
        analyticsMartStore.saveOperations(mart);
    }

    private void materializeRidesMart(RidesMart mart) {
        curatedMartWriter.writeRides(mart);
        analyticsMartStore.saveRides(mart);
    }

    private void materializeReservationsMart(ReservationsMart mart) {
        curatedMartWriter.writeReservations(mart);
        analyticsMartStore.saveReservations(mart);
    }

    private void materializeUsersMart(UsersMart mart) {
        curatedMartWriter.writeUsers(mart);
        analyticsMartStore.saveUsers(mart);
    }

    private void seedExistingState(
            List<TrustedEvent> events,
            Map<VehicleId, VehicleTracker> vehicles,
            Map<String, ReservationRecord> reservations,
            Map<String, RelocationOrderRecord> orders,
            Map<UserId, UserRoleState> userRoles) {
        Set<VehicleId> vehicleIds = new HashSet<>();
        Set<String> reservationIds = new HashSet<>();
        Set<String> orderIds = new HashSet<>();
        Set<UserId> userIds = new HashSet<>();

        for (TrustedEvent event : events) {
            Map<String, Object> payload = event.payload();
            if (payload.get("vehicleId") instanceof String rawVid && !rawVid.isBlank()) {
                vehicleIds.add(new VehicleId(rawVid.trim()));
            }
            if (payload.get("vehicleIds") instanceof List<?> rawList) {
                for (Object item : rawList) {
                    if (item instanceof String rawVid && !rawVid.isBlank()) {
                        vehicleIds.add(new VehicleId(rawVid.trim()));
                    }
                }
            }

            if (payload.get("reservationId") instanceof String rawRes && !rawRes.isBlank()) {
                reservationIds.add(rawRes.trim());
            }
            if (payload.get("relocationOrderId") instanceof String rawOrder && !rawOrder.isBlank()) {
                orderIds.add(rawOrder.trim());
            }
            if (payload.get("userId") instanceof String rawUid && !rawUid.isBlank()) {
                userIds.add(new UserId(rawUid.trim()));
            }
        }

        for (VehicleId vehicleId : vehicleIds) {
            if (builderStateStore.loadVehicle(vehicleId) instanceof Lookup.Found<VehicleTracker> found) {
                vehicles.put(vehicleId, found.value());
            }
        }
        for (String reservationId : reservationIds) {
            if (builderStateStore.loadReservation(reservationId) instanceof Lookup.Found<ReservationRecord> found) {
                reservations.put(reservationId, found.value());
            }
        }
        for (String orderId : orderIds) {
            if (builderStateStore.loadRelocationOrder(orderId) instanceof Lookup.Found<RelocationOrderRecord> found) {
                orders.put(orderId, found.value());
            }
        }
        for (UserId userId : userIds) {
            if (builderStateStore.loadUserRole(userId) instanceof Lookup.Found<UserRoleState> found) {
                userRoles.put(userId, found.value());
            }
        }
    }

    private void persistAuxiliaryState(
            Map<VehicleId, VehicleTracker> vehicles,
            Map<String, ReservationRecord> reservations,
            Map<String, RelocationOrderRecord> orders,
            Map<UserId, UserRoleState> userRoles) {
        for (VehicleTracker tracker : vehicles.values()) {
            builderStateStore.saveVehicle(tracker);
        }
        for (ReservationRecord reservation : reservations.values()) {
            builderStateStore.saveReservation(reservation);
        }
        for (RelocationOrderRecord order : orders.values()) {
            builderStateStore.saveRelocationOrder(order);
        }
        for (UserRoleState roleState : userRoles.values()) {
            builderStateStore.saveUserRole(roleState);
        }
    }
}
