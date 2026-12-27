package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodKey;
import com.urbanmove.datamartsbuilder.architecture.model.common.PeriodType;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.OperationsMart.OperationsMetrics;
import com.urbanmove.datamartsbuilder.architecture.model.state.RelocationOrderRecord;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Construye dm_operations cruzando RelocationOrderCreated (strategy/quantity)
 * con RelocationOrderCompleted.
 */
final class OperationsMartAggregator {

	private record RouteKey(
			ZoneId sourceZoneId,
			ZoneId targetZoneId,
			VehicleType vehicleType,
			RelocationStrategy strategy) implements Comparable<RouteKey> {
		@Override
		public int compareTo(RouteKey other) {
			int cmp = sourceZoneId.value().compareTo(other.sourceZoneId.value());
			if (cmp != 0)
				return cmp;
			cmp = targetZoneId.value().compareTo(other.targetZoneId.value());
			if (cmp != 0)
				return cmp;
			cmp = vehicleType.name().compareTo(other.vehicleType.name());
			return cmp != 0 ? cmp : strategy.name().compareTo(other.strategy.name());
		}
	}

	private static final class Accumulator {
		int ordersCreated;
		int ordersCompleted;
		int plannedVehicles;
		int movedVehicles;
		long totalExecutionSeconds;
		long totalDelaySeconds;
		int onTimeOrders;
	}

	List<OperationsMart> aggregate(
			List<TrustedEvent> sortedEvents,
			Map<String, RelocationOrderRecord> orderState,
			Instant generatedAt) {
		Set<String> pendingOrders = new HashSet<>();
		Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod = new TreeMap<>(
				Comparator.comparing((PeriodKey periodKey) -> periodKey.periodType().name())
						.thenComparing(PeriodKey::period));

		accumulateOrderEvents(sortedEvents, orderState, pendingOrders, byPeriod);
		Map<RouteKey, Integer> pendingByRoute = countPendingByRoute(pendingOrders, orderState);
		return buildOperationsMarts(byPeriod, pendingByRoute, generatedAt);
	}

	private static void accumulateOrderEvents(
			List<TrustedEvent> sortedEvents,
			Map<String, RelocationOrderRecord> orderState,
			Set<String> pendingOrders,
			Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod) {
		for (TrustedEvent event : sortedEvents) {
			Map<String, Object> payload = event.payload();
			switch (event.eventType()) {
				case "RelocationOrderCreated" ->
					recordOrderCreated(event, payload, orderState, pendingOrders, byPeriod);
				case "RelocationOrderCompleted" -> recordOrderCompleted(payload, orderState, pendingOrders, byPeriod);
				default -> {
				}
			}
		}
	}

	private static void recordOrderCreated(
			TrustedEvent event,
			Map<String, Object> payload,
			Map<String, RelocationOrderRecord> orderState,
			Set<String> pendingOrders,
			Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod) {
		String orderId = PayloadReader.requiredString(payload, "relocationOrderId");
		ZoneId source = PayloadReader.zoneId(payload, "sourceZoneId");
		ZoneId target = PayloadReader.zoneId(payload, "targetZoneId");
		VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
		int quantity = PayloadReader.requiredInt(payload, "quantity");
		RelocationStrategy strategy = PayloadReader.relocationStrategy(payload, "strategy");

		orderState.put(orderId, new RelocationOrderRecord(
				orderId, source, target, vehicleType, strategy, quantity, event.timestamp(), null));
		pendingOrders.add(orderId);

		RouteKey routeKey = new RouteKey(source, target, vehicleType, strategy);
		for (PeriodType periodType : PeriodType.values()) {
			Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(periodType, event.timestamp()), routeKey);
			acc.ordersCreated++;
			acc.plannedVehicles += quantity;
		}
	}

	private static void recordOrderCompleted(
			Map<String, Object> payload,
			Map<String, RelocationOrderRecord> orderState,
			Set<String> pendingOrders,
			Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod) {
		String orderId = PayloadReader.requiredString(payload, "relocationOrderId");
		ZoneId source = PayloadReader.zoneId(payload, "sourceZoneId");
		ZoneId target = PayloadReader.zoneId(payload, "targetZoneId");
		VehicleType vehicleType = PayloadReader.vehicleType(payload, "vehicleType");
		List<String> vehicleIds = PayloadReader.requiredStringList(payload, "vehicleIds");
		Instant createdAt = PayloadReader.requiredInstant(payload, "createdAt");
		Instant completedAt = PayloadReader.requiredInstant(payload, "completedAt");
		long delaySeconds = Math.max(0L, PayloadReader.requiredLong(payload, "delaySeconds"));

		RelocationOrderRecord createdRecord = orderState.get(orderId);
		RelocationStrategy strategy = createdRecord != null
				? createdRecord.strategy()
				: RelocationStrategy.THRESHOLD_RULE;
		pendingOrders.remove(orderId);

		long executionSeconds = Math.max(0L, Duration.between(createdAt, completedAt).getSeconds());
		RouteKey routeKey = new RouteKey(source, target, vehicleType, strategy);
		for (PeriodType periodType : PeriodType.values()) {
			Accumulator acc = accumulator(byPeriod, PeriodKey.forInstant(periodType, completedAt), routeKey);
			acc.ordersCompleted++;
			acc.movedVehicles += vehicleIds.size();
			acc.totalExecutionSeconds += executionSeconds;
			acc.totalDelaySeconds += delaySeconds;
			if (delaySeconds == 0L)
				acc.onTimeOrders++;
		}
	}

	private static Map<RouteKey, Integer> countPendingByRoute(
			Set<String> pendingOrders,
			Map<String, RelocationOrderRecord> orderState) {
		Map<RouteKey, Integer> pendingByRoute = new HashMap<>();
		for (String pendingId : pendingOrders) {
			RelocationOrderRecord record = orderState.get(pendingId);
			if (record != null) {
				RouteKey routeKey = new RouteKey(
						record.sourceZoneId(), record.targetZoneId(), record.vehicleType(), record.strategy());
				pendingByRoute.merge(routeKey, 1, Integer::sum);
			}
		}

		return pendingByRoute;
	}

	private static List<OperationsMart> buildOperationsMarts(
			Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod,
			Map<RouteKey, Integer> pendingByRoute,
			Instant generatedAt) {
		List<OperationsMart> marts = new ArrayList<>(byPeriod.size());
		for (Map.Entry<PeriodKey, Map<RouteKey, Accumulator>> entry : byPeriod.entrySet()) {
			List<OperationsMetrics> items = new ArrayList<>(entry.getValue().size());
			for (Map.Entry<RouteKey, Accumulator> routeEntry : entry.getValue().entrySet())
				items.add(toOperationsMetrics(entry.getKey(), routeEntry.getKey(), routeEntry.getValue(),
						pendingByRoute));
			marts.add(new OperationsMart(entry.getKey(), generatedAt, items));
		}

		return marts;
	}

	private static OperationsMetrics toOperationsMetrics(
			PeriodKey periodKey,
			RouteKey routeKey,
			Accumulator accumulator,
			Map<RouteKey, Integer> pendingByRoute) {
		int pendingCount = periodKey.periodType() == PeriodType.ALL
				? pendingByRoute.getOrDefault(routeKey, 0)
				: Math.max(0, accumulator.ordersCreated - accumulator.ordersCompleted);
		double completionRate = accumulator.ordersCreated == 0
				? 0.0
				: Math.min(1.0, (double) accumulator.ordersCompleted / accumulator.ordersCreated);
		double avgExecutionSeconds = accumulator.ordersCompleted == 0
				? 0.0
				: (double) accumulator.totalExecutionSeconds / accumulator.ordersCompleted;
		double avgDelaySeconds = accumulator.ordersCompleted == 0
				? 0.0
				: (double) accumulator.totalDelaySeconds / accumulator.ordersCompleted;
		double onTimeRate = accumulator.ordersCompleted == 0
				? 0.0
				: Math.min(1.0, (double) accumulator.onTimeOrders / accumulator.ordersCompleted);

		return new OperationsMetrics(
				routeKey.sourceZoneId(),
				routeKey.targetZoneId(),
				routeKey.vehicleType(),
				routeKey.strategy(),
				accumulator.ordersCreated,
				accumulator.ordersCompleted,
				pendingCount,
				completionRate,
				accumulator.plannedVehicles,
				accumulator.movedVehicles,
				accumulator.totalExecutionSeconds,
				avgExecutionSeconds,
				accumulator.totalDelaySeconds,
				avgDelaySeconds,
				accumulator.onTimeOrders,
				onTimeRate);
	}

	private static Accumulator accumulator(
			Map<PeriodKey, Map<RouteKey, Accumulator>> byPeriod,
			PeriodKey periodKey,
			RouteKey routeKey) {
		return byPeriod
				.computeIfAbsent(periodKey, ignored -> new TreeMap<>())
				.computeIfAbsent(routeKey, ignored -> new Accumulator());
	}
}
