package com.urbanmove.analytics.infrastructure.out.persistence;

import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.GSI1_SK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.PK;
import static com.urbanmove.analytics.infrastructure.out.persistence.AnalyticsTable.SK;

import com.urbanmove.analytics.architecture.model.access.Role;
import com.urbanmove.analytics.architecture.model.access.UserId;
import com.urbanmove.analytics.architecture.model.common.InstantRange;
import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import com.urbanmove.analytics.architecture.model.common.RelocationStrategy;
import com.urbanmove.analytics.architecture.model.common.TimeSlotLabel;
import com.urbanmove.analytics.architecture.model.common.VehicleType;
import com.urbanmove.analytics.architecture.model.common.ZoneId;
import com.urbanmove.analytics.architecture.model.common.ZoneRef;
import com.urbanmove.analytics.architecture.model.demand.BalanceStatus;
import com.urbanmove.analytics.architecture.model.demand.DemandGrain;
import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.fleet.FleetStateBreakdown;
import com.urbanmove.analytics.architecture.model.maintenance.CompletedByWork;
import com.urbanmove.analytics.architecture.model.maintenance.MaintenanceMetrics;
import com.urbanmove.analytics.architecture.model.maintenance.WithdrawalsByReason;
import com.urbanmove.analytics.architecture.model.operations.OperationsMetrics;
import com.urbanmove.analytics.architecture.model.reservations.ReservationMetrics;
import com.urbanmove.analytics.architecture.model.rides.RideMetrics;
import com.urbanmove.analytics.architecture.model.summary.AnalyticsSummary;
import com.urbanmove.analytics.architecture.model.users.UserMetrics;
import com.urbanmove.analytics.architecture.model.users.UsersSummary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;

/**
 * Mapeo bidireccional entre los modelos de dominio de analytics y los ítems
 * DynamoDB de `urbanmove-analytics`.
 */
public final class AnalyticsItems {

	public static final String SUMMARY_META_SK = "SUMMARY#META";
	public static final String LATEST_PERIOD_SK = "LATEST";
	public static final String USER_SK_PREFIX = "USER#";

	private AnalyticsItems() {
	}

	public static Map<String, AttributeValue> latestPeriodItem(PeriodType periodType, PeriodId period) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		return Map.of(
				PK, stringAttr(AnalyticsTable.latestPeriodPk(periodType)),
				SK, stringAttr(LATEST_PERIOD_SK),
				"periodType", stringAttr(periodType.name()),
				"period", stringAttr(period.value()));
	}

	/**
	 * Resuelve el periodo solicitado o el último periodo materializado para el tipo
	 * dado.
	 */
	public static PeriodId resolveTargetPeriod(
			DynamoDbClient dynamo, String tableName, PeriodType periodType, PeriodId period) {
		if (period != null)
			return period;
		return resolveLatestPeriod(dynamo, tableName, periodType).orElse(PeriodId.ALL);
	}

	public static Optional<PeriodId> resolveLatestPeriod(
			DynamoDbClient dynamo, String tableName, PeriodType periodType) {
		Objects.requireNonNull(dynamo, "dynamo");
		Objects.requireNonNull(tableName, "tableName");
		Objects.requireNonNull(periodType, "periodType");
		if (periodType == PeriodType.ALL)
			return Optional.of(PeriodId.ALL);

		Map<String, AttributeValue> item = dynamo.getItem(request -> request
				.tableName(tableName)
				.key(Map.of(
						PK, stringAttr(AnalyticsTable.latestPeriodPk(periodType)),
						SK, stringAttr(LATEST_PERIOD_SK))))
				.item();
		if (item == null || item.isEmpty() || !item.containsKey("period"))
			return Optional.empty();

		return Optional.of(new PeriodId(requireString(item, "period")));
	}

	public static List<Map<String, AttributeValue>> queryByPk(
			DynamoDbClient dynamo, String tableName, String pk) {
		Objects.requireNonNull(dynamo, "dynamo");
		Objects.requireNonNull(tableName, "tableName");
		Objects.requireNonNull(pk, "pk");
		return paginateQuery(startKey -> {
			QueryRequest.Builder request = QueryRequest.builder()
					.tableName(tableName)
					.keyConditionExpression("#pk = :pk")
					.expressionAttributeNames(Map.of("#pk", PK))
					.expressionAttributeValues(Map.of(":pk", stringAttr(pk)));
			if (startKey != null)
				request.exclusiveStartKey(startKey);
			return dynamo.query(request.build());
		});
	}

	/** Ejecuta una consulta DynamoDB paginada hasta agotar `LastEvaluatedKey`. */
	public static List<Map<String, AttributeValue>> paginateQuery(
			java.util.function.Function<Map<String, AttributeValue>, QueryResponse> pageFetcher) {
		List<Map<String, AttributeValue>> items = new ArrayList<>();
		Map<String, AttributeValue> startKey = null;
		do {
			QueryResponse response = pageFetcher.apply(startKey);
			items.addAll(response.items());
			startKey = response.hasLastEvaluatedKey() && !response.lastEvaluatedKey().isEmpty()
					? response.lastEvaluatedKey()
					: null;
		} while (startKey != null);
		return items;
	}

	public static Map<String, AttributeValue> toItem(AnalyticsSummary summary) {
		Objects.requireNonNull(summary, "summary");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.summaryPk(summary.periodType(), summary.period())));
		item.put(SK, stringAttr(SUMMARY_META_SK));
		item.put("periodType", stringAttr(summary.periodType().name()));
		item.put("period", stringAttr(summary.period().value()));
		item.put("generatedAt", stringAttr(summary.generatedAt().toString()));
		item.put("fleet", mapAttr(Map.of(
				"totalVehicles", numberAttr(summary.fleet().totalVehicles()),
				"available", numberAttr(summary.fleet().available()),
				"reserved", numberAttr(summary.fleet().reserved()),
				"inUse", numberAttr(summary.fleet().inUse()),
				"lowBattery", numberAttr(summary.fleet().lowBattery()),
				"withdrawn", numberAttr(summary.fleet().withdrawn()),
				"retired", numberAttr(summary.fleet().retired()))));
		item.put("users", mapAttr(Map.of(
				"registeredUsersCount", numberAttr(summary.users().registeredUsersCount()),
				"activeUsersCount", numberAttr(summary.users().activeUsersCount()))));
		item.put("reservations", mapAttr(Map.of(
				"createdCount", numberAttr(summary.reservations().createdCount()),
				"expiredCount", numberAttr(summary.reservations().expiredCount()),
				"cancelledCount", numberAttr(summary.reservations().cancelledCount()),
				"expirationRate", numberAttr(summary.reservations().expirationRate()),
				"unusedRate", numberAttr(summary.reservations().unusedRate()))));
		item.put("rides", mapAttr(Map.of(
				"totalRidesCount", numberAttr(summary.rides().totalRidesCount()),
				"avgDurationMinutes", numberAttr(summary.rides().avgDurationMinutes()),
				"avgCostEur", numberAttr(summary.rides().avgCostEur()),
				"totalRevenueEur", numberAttr(summary.rides().totalRevenueEur()))));
		item.put("maintenance", mapAttr(Map.of(
				"lowBatteryPendingCount", numberAttr(summary.maintenance().lowBatteryPendingCount()),
				"withdrawnPendingCount", numberAttr(summary.maintenance().withdrawnPendingCount()),
				"completedOrdersCount", numberAttr(summary.maintenance().completedOrdersCount()),
				"mttrHours", numberAttr(summary.maintenance().mttrHours()))));
		item.put("operations", mapAttr(Map.of(
				"ordersCreatedCount", numberAttr(summary.operations().ordersCreatedCount()),
				"ordersCompletedCount", numberAttr(summary.operations().ordersCompletedCount()),
				"ordersPendingCount", numberAttr(summary.operations().ordersPendingCount()),
				"avgDelaySeconds", numberAttr(summary.operations().avgDelaySeconds()))));
		item.put("demand", mapAttr(Map.of(
				"activeHotspotsCount", numberAttr(summary.demand().activeHotspotsCount()),
				"totalDemandSignals", numberAttr(summary.demand().totalDemandSignals()))));
		return item;
	}

	public static AnalyticsSummary summaryFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new AnalyticsSummary(
				PeriodType.fromValue(requireString(item, "periodType")),
				new PeriodId(requireString(item, "period")),
				Instant.parse(requireString(item, "generatedAt")),
				fleetSummaryFromMap(requireMap(item, "fleet")),
				usersSummaryFromMap(requireMap(item, "users")),
				reservationsSummaryFromMap(requireMap(item, "reservations")),
				ridesSummaryFromMap(requireMap(item, "rides")),
				maintenanceSummaryFromMap(requireMap(item, "maintenance")),
				operationsSummaryFromMap(requireMap(item, "operations")),
				demandSummaryFromMap(requireMap(item, "demand")));
	}

	private static AnalyticsSummary.FleetSummary fleetSummaryFromMap(Map<String, AttributeValue> fleet) {
		return new AnalyticsSummary.FleetSummary(
				requireInt(fleet, "totalVehicles"),
				requireInt(fleet, "available"),
				requireInt(fleet, "reserved"),
				requireInt(fleet, "inUse"),
				requireInt(fleet, "lowBattery"),
				requireInt(fleet, "withdrawn"),
				requireInt(fleet, "retired"));
	}

	private static AnalyticsSummary.UsersSummary usersSummaryFromMap(Map<String, AttributeValue> users) {
		return new AnalyticsSummary.UsersSummary(
				requireInt(users, "registeredUsersCount"),
				requireInt(users, "activeUsersCount"));
	}

	private static AnalyticsSummary.ReservationsSummary reservationsSummaryFromMap(
			Map<String, AttributeValue> reservations) {
		return new AnalyticsSummary.ReservationsSummary(
				requireInt(reservations, "createdCount"),
				requireInt(reservations, "expiredCount"),
				requireInt(reservations, "cancelledCount"),
				requireDouble(reservations, "expirationRate"),
				requireDouble(reservations, "unusedRate"));
	}

	private static AnalyticsSummary.RidesSummary ridesSummaryFromMap(Map<String, AttributeValue> rides) {
		return new AnalyticsSummary.RidesSummary(
				requireInt(rides, "totalRidesCount"),
				requireDouble(rides, "avgDurationMinutes"),
				requireDouble(rides, "avgCostEur"),
				requireDouble(rides, "totalRevenueEur"));
	}

	private static AnalyticsSummary.MaintenanceSummary maintenanceSummaryFromMap(
			Map<String, AttributeValue> maintenance) {
		return new AnalyticsSummary.MaintenanceSummary(
				requireInt(maintenance, "lowBatteryPendingCount"),
				requireInt(maintenance, "withdrawnPendingCount"),
				requireInt(maintenance, "completedOrdersCount"),
				requireDouble(maintenance, "mttrHours"));
	}

	private static AnalyticsSummary.OperationsSummary operationsSummaryFromMap(
			Map<String, AttributeValue> operations) {
		return new AnalyticsSummary.OperationsSummary(
				requireInt(operations, "ordersCreatedCount"),
				requireInt(operations, "ordersCompletedCount"),
				requireInt(operations, "ordersPendingCount"),
				requireDouble(operations, "avgDelaySeconds"));
	}

	private static AnalyticsSummary.DemandSummary demandSummaryFromMap(Map<String, AttributeValue> demand) {
		return new AnalyticsSummary.DemandSummary(
				requireInt(demand, "activeHotspotsCount"),
				requireInt(demand, "totalDemandSignals"));
	}

	public static Map<String, AttributeValue> toItem(DemandSlot slot, Instant generatedAt) {
		Objects.requireNonNull(slot, "slot");
		Objects.requireNonNull(generatedAt, "generatedAt");
		DemandGrain grain = slot.vehicleType() == null ? DemandGrain.ZONE_HOUR : DemandGrain.ZONE_HOUR_TYPE;
		String typeSuffix = slot.vehicleType() == null ? "ALL" : "TYPE#" + slot.vehicleType().name();

		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.demandHourPk(slot.timeSlot().start())));
		item.put(SK, stringAttr("ZONE#" + slot.zoneId().value() + "#" + typeSuffix));
		item.put("grain", stringAttr(grain.name()));
		item.put("timeSlotStart", stringAttr(AnalyticsTable.formatUtcMillis(slot.timeSlot().start())));
		item.put("timeSlotEnd", stringAttr(AnalyticsTable.formatUtcMillis(slot.timeSlot().end())));
		item.put("zoneId", stringAttr(slot.zoneId().value()));
		if (slot.vehicleType() != null)
			item.put("vehicleType", stringAttr(slot.vehicleType().name()));
		item.put("availableAtEnd", numberAttr(slot.availableAtEnd()));
		item.put("demandSignals", numberAttr(slot.demandSignals()));
		item.put("reservationsCount", numberAttr(slot.reservationsCount()));
		item.put("directRidesCount", numberAttr(slot.directRidesCount()));
		item.put("hotspot", AttributeValue.fromBool(slot.hotspot()));
		item.put("balanceStatus", stringAttr(slot.balanceStatus().name()));
		if (slot.deficitAmount() != null)
			item.put("deficitAmount", numberAttr(slot.deficitAmount()));
		if (slot.surplusAmount() != null)
			item.put("surplusAmount", numberAttr(slot.surplusAmount()));
		if (slot.hotspot()) {
			int score = slot.deficitAmount() != null ? slot.deficitAmount() : 0;
			item.put(GSI1_PK, stringAttr(AnalyticsTable.demandHotspotsPk(slot.timeSlot().start())));
			item.put(GSI1_SK, stringAttr(String.format("%04d#%s#%s", score, slot.zoneId().value(), typeSuffix)));
		}

		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static DemandSlot demandSlotFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		VehicleType vehicleType = optionalString(item, "vehicleType")
				.map(VehicleType::fromValue)
				.orElse(null);
		return new DemandSlot(
				new InstantRange(
						Instant.parse(requireString(item, "timeSlotStart")),
						Instant.parse(requireString(item, "timeSlotEnd"))),
				new ZoneId(requireString(item, "zoneId")),
				vehicleType,
				requireInt(item, "availableAtEnd"),
				requireInt(item, "demandSignals"),
				requireInt(item, "reservationsCount"),
				requireInt(item, "directRidesCount"),
				requireBoolean(item, "hotspot"),
				BalanceStatus.fromValue(requireString(item, "balanceStatus")),
				optionalInt(item, "deficitAmount").orElse(null),
				optionalInt(item, "surplusAmount").orElse(null));
	}

	public static DemandGrain demandGrainFromItem(Map<String, AttributeValue> item) {
		return optionalString(item, "grain")
				.map(raw -> switch (raw) {
					case "ZONE_HOUR" -> DemandGrain.ZONE_HOUR;
					default -> DemandGrain.ZONE_HOUR_TYPE;
				})
				.orElseGet(() -> item.containsKey("vehicleType")
						? DemandGrain.ZONE_HOUR_TYPE
						: DemandGrain.ZONE_HOUR);
	}

	public static Map<String, AttributeValue> toItem(
			FleetStateBreakdown breakdown, Instant snapshotAt, Instant generatedAt) {
		Objects.requireNonNull(breakdown, "breakdown");
		Objects.requireNonNull(snapshotAt, "snapshotAt");
		Objects.requireNonNull(generatedAt, "generatedAt");
		String zoneKey = breakdown.zoneRef().isPresent() ? breakdown.zoneRef().asNullableValue() : "NONE";

		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.FLEET_CURRENT_PK));
		item.put(SK, stringAttr("ZONE#" + zoneKey + "#TYPE#" + breakdown.vehicleType().name()));
		if (breakdown.zoneRef().isPresent())
			item.put("zoneId", stringAttr(breakdown.zoneRef().asNullableValue()));
		item.put("vehicleType", stringAttr(breakdown.vehicleType().name()));
		item.put("availableCount", numberAttr(breakdown.availableCount()));
		item.put("reservedCount", numberAttr(breakdown.reservedCount()));
		item.put("inUseCount", numberAttr(breakdown.inUseCount()));
		item.put("lowBatteryCount", numberAttr(breakdown.lowBatteryCount()));
		item.put("withdrawnCount", numberAttr(breakdown.withdrawnCount()));
		item.put("chargingCount", numberAttr(breakdown.chargingCount()));
		item.put("repairingCount", numberAttr(breakdown.repairingCount()));
		item.put("readyForServiceCount", numberAttr(breakdown.readyForServiceCount()));
		item.put("retiredCount", numberAttr(breakdown.retiredCount()));
		item.put("totalCount", numberAttr(breakdown.totalCount()));
		item.put("activeFleetCount", numberAttr(breakdown.activeFleetCount()));
		item.put("snapshotAt", stringAttr(snapshotAt.toString()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static FleetStateBreakdown fleetFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		ZoneRef zoneRef = optionalString(item, "zoneId")
				.<ZoneRef>map(ZoneId::new)
				.orElse(ZoneRef.NONE);
		return new FleetStateBreakdown(
				zoneRef,
				VehicleType.fromValue(requireString(item, "vehicleType")),
				requireInt(item, "availableCount"),
				requireInt(item, "reservedCount"),
				requireInt(item, "inUseCount"),
				requireInt(item, "lowBatteryCount"),
				requireInt(item, "withdrawnCount"),
				requireInt(item, "chargingCount"),
				requireInt(item, "repairingCount"),
				requireInt(item, "readyForServiceCount"),
				requireInt(item, "retiredCount"),
				requireInt(item, "totalCount"),
				requireInt(item, "activeFleetCount"));
	}

	public static Map<String, AttributeValue> toItem(
			PeriodType periodType, PeriodId period, MaintenanceMetrics metrics, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(metrics, "metrics");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.maintenancePk(periodType, period)));
		item.put(SK, stringAttr("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
		item.put("zoneId", stringAttr(metrics.zoneId().value()));
		item.put("vehicleType", stringAttr(metrics.vehicleType().name()));
		item.put("lowBatteryAlertsCount", numberAttr(metrics.lowBatteryAlertsCount()));
		item.put("lowBatteryPendingCount", numberAttr(metrics.lowBatteryPendingCount()));
		item.put("withdrawnPendingCount", numberAttr(metrics.withdrawnPendingCount()));
		item.put("withdrawalsByReason", mapAttr(Map.of(
				"LOW_BATTERY", numberAttr(metrics.withdrawalsByReason().lowBattery()),
				"BREAKDOWN", numberAttr(metrics.withdrawalsByReason().breakdown()),
				"EXCESS_USAGE", numberAttr(metrics.withdrawalsByReason().excessUsage()),
				"INSPECTION", numberAttr(metrics.withdrawalsByReason().inspection()),
				"VANDALISM", numberAttr(metrics.withdrawalsByReason().vandalism()))));
		item.put("completedOrdersCount", numberAttr(metrics.completedOrdersCount()));
		item.put("completedByWork", mapAttr(Map.of(
				"RECHARGE", numberAttr(metrics.completedByWork().recharge()),
				"REPAIR", numberAttr(metrics.completedByWork().repair()),
				"INSPECTION", numberAttr(metrics.completedByWork().inspection()))));
		item.put("totalOutOfServiceSeconds", numberAttr(metrics.totalOutOfServiceSeconds()));
		item.put("mttrSeconds", numberAttr(metrics.mttrSeconds()));
		item.put("mttrHours", numberAttr(metrics.mttrHours()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static MaintenanceMetrics maintenanceFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		Map<String, AttributeValue> reasons = requireMap(item, "withdrawalsByReason");
		Map<String, AttributeValue> work = requireMap(item, "completedByWork");
		return new MaintenanceMetrics(
				new ZoneId(requireString(item, "zoneId")),
				VehicleType.fromValue(requireString(item, "vehicleType")),
				requireInt(item, "lowBatteryAlertsCount"),
				requireInt(item, "lowBatteryPendingCount"),
				requireInt(item, "withdrawnPendingCount"),
				new WithdrawalsByReason(
						requireInt(reasons, "LOW_BATTERY"),
						requireInt(reasons, "BREAKDOWN"),
						requireInt(reasons, "EXCESS_USAGE"),
						requireInt(reasons, "INSPECTION"),
						requireInt(reasons, "VANDALISM")),
				requireInt(item, "completedOrdersCount"),
				new CompletedByWork(
						requireInt(work, "RECHARGE"),
						requireInt(work, "REPAIR"),
						requireInt(work, "INSPECTION")),
				requireLong(item, "totalOutOfServiceSeconds"),
				requireDouble(item, "mttrSeconds"),
				requireDouble(item, "mttrHours"));
	}

	public static Map<String, AttributeValue> toItem(
			PeriodType periodType, PeriodId period, OperationsMetrics metrics, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(metrics, "metrics");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.operationsPk(periodType, period)));
		item.put(SK, stringAttr("ROUTE#" + metrics.sourceZoneId().value()
				+ "#" + metrics.targetZoneId().value()
				+ "#TYPE#" + metrics.vehicleType().name()
				+ "#" + metrics.strategy().name()));
		item.put("sourceZoneId", stringAttr(metrics.sourceZoneId().value()));
		item.put("targetZoneId", stringAttr(metrics.targetZoneId().value()));
		item.put("vehicleType", stringAttr(metrics.vehicleType().name()));
		item.put("strategy", stringAttr(metrics.strategy().name()));
		item.put("ordersCreatedCount", numberAttr(metrics.ordersCreatedCount()));
		item.put("ordersCompletedCount", numberAttr(metrics.ordersCompletedCount()));
		item.put("ordersPendingCount", numberAttr(metrics.ordersPendingCount()));
		item.put("completionRate", numberAttr(metrics.completionRate()));
		item.put("plannedVehiclesCount", numberAttr(metrics.plannedVehiclesCount()));
		item.put("movedVehiclesCount", numberAttr(metrics.movedVehiclesCount()));
		item.put("totalExecutionSeconds", numberAttr(metrics.totalExecutionSeconds()));
		item.put("avgExecutionSeconds", numberAttr(metrics.avgExecutionSeconds()));
		item.put("totalDelaySeconds", numberAttr(metrics.totalDelaySeconds()));
		item.put("avgDelaySeconds", numberAttr(metrics.avgDelaySeconds()));
		item.put("onTimeOrdersCount", numberAttr(metrics.onTimeOrdersCount()));
		item.put("onTimeRate", numberAttr(metrics.onTimeRate()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static OperationsMetrics operationsFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new OperationsMetrics(
				new ZoneId(requireString(item, "sourceZoneId")),
				new ZoneId(requireString(item, "targetZoneId")),
				VehicleType.fromValue(requireString(item, "vehicleType")),
				RelocationStrategy.fromValue(requireString(item, "strategy")),
				requireInt(item, "ordersCreatedCount"),
				requireInt(item, "ordersCompletedCount"),
				requireInt(item, "ordersPendingCount"),
				requireDouble(item, "completionRate"),
				requireInt(item, "plannedVehiclesCount"),
				requireInt(item, "movedVehiclesCount"),
				requireLong(item, "totalExecutionSeconds"),
				requireDouble(item, "avgExecutionSeconds"),
				requireLong(item, "totalDelaySeconds"),
				requireDouble(item, "avgDelaySeconds"),
				requireInt(item, "onTimeOrdersCount"),
				requireDouble(item, "onTimeRate"));
	}

	public static Map<String, AttributeValue> toItem(
			PeriodType periodType, PeriodId period, RideMetrics metrics, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(metrics, "metrics");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.ridesPk(periodType, period)));
		item.put(SK, stringAttr("OD#" + metrics.originZoneId().value()
				+ "#" + metrics.destinationZoneId().value()
				+ "#SLOT#" + metrics.timeSlotLabel().value()
				+ "#TYPE#" + metrics.vehicleType().name()));
		item.put("originZoneId", stringAttr(metrics.originZoneId().value()));
		item.put("destinationZoneId", stringAttr(metrics.destinationZoneId().value()));
		item.put("vehicleType", stringAttr(metrics.vehicleType().name()));
		item.put("timeSlotLabel", stringAttr(metrics.timeSlotLabel().value()));
		item.put("ridesCount", numberAttr(metrics.ridesCount()));
		item.put("totalDurationSeconds", numberAttr(metrics.totalDurationSeconds()));
		item.put("avgDurationSeconds", numberAttr(metrics.avgDurationSeconds()));
		item.put("avgDurationMinutes", numberAttr(metrics.avgDurationMinutes()));
		if (metrics.totalDistanceKm() != null)
			item.put("totalDistanceKm", numberAttr(metrics.totalDistanceKm()));
		if (metrics.avgDistanceKm() != null)
			item.put("avgDistanceKm", numberAttr(metrics.avgDistanceKm()));
		item.put("totalRevenueEur", numberAttr(metrics.totalRevenueEur()));
		item.put("avgCostEur", numberAttr(metrics.avgCostEur()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static RideMetrics ridesFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new RideMetrics(
				new ZoneId(requireString(item, "originZoneId")),
				new ZoneId(requireString(item, "destinationZoneId")),
				VehicleType.fromValue(requireString(item, "vehicleType")),
				new TimeSlotLabel(requireString(item, "timeSlotLabel")),
				requireInt(item, "ridesCount"),
				requireLong(item, "totalDurationSeconds"),
				requireDouble(item, "avgDurationSeconds"),
				requireDouble(item, "avgDurationMinutes"),
				optionalDouble(item, "totalDistanceKm").orElse(null),
				optionalDouble(item, "avgDistanceKm").orElse(null),
				requireDouble(item, "totalRevenueEur"),
				requireDouble(item, "avgCostEur"));
	}

	public static Map<String, AttributeValue> toItem(
			PeriodType periodType, PeriodId period, ReservationMetrics metrics, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(metrics, "metrics");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.reservationsPk(periodType, period)));
		item.put(SK, stringAttr("ZONE#" + metrics.zoneId().value() + "#TYPE#" + metrics.vehicleType().name()));
		item.put("zoneId", stringAttr(metrics.zoneId().value()));
		item.put("vehicleType", stringAttr(metrics.vehicleType().name()));
		item.put("createdCount", numberAttr(metrics.createdCount()));
		item.put("convertedCount", numberAttr(metrics.convertedCount()));
		item.put("cancelledCount", numberAttr(metrics.cancelledCount()));
		item.put("expiredCount", numberAttr(metrics.expiredCount()));
		item.put("unusedCount", numberAttr(metrics.unusedCount()));
		item.put("expirationRate", numberAttr(metrics.expirationRate()));
		item.put("cancellationRate", numberAttr(metrics.cancellationRate()));
		item.put("unusedRate", numberAttr(metrics.unusedRate()));
		item.put("conversionRate", numberAttr(metrics.conversionRate()));
		if (metrics.avgReservationLeadSeconds() != null)
			item.put("avgReservationLeadSeconds", numberAttr(metrics.avgReservationLeadSeconds()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static ReservationMetrics reservationsFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new ReservationMetrics(
				new ZoneId(requireString(item, "zoneId")),
				VehicleType.fromValue(requireString(item, "vehicleType")),
				requireInt(item, "createdCount"),
				requireInt(item, "convertedCount"),
				requireInt(item, "cancelledCount"),
				requireInt(item, "expiredCount"),
				requireInt(item, "unusedCount"),
				requireDouble(item, "expirationRate"),
				requireDouble(item, "cancellationRate"),
				requireDouble(item, "unusedRate"),
				requireDouble(item, "conversionRate"),
				optionalDouble(item, "avgReservationLeadSeconds").orElse(null));
	}

	public static Map<String, AttributeValue> toSummaryItem(
			PeriodType periodType, PeriodId period, UsersSummary summary, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(summary, "summary");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.usersPk(periodType, period)));
		item.put(SK, stringAttr(SUMMARY_META_SK));
		item.put("registeredUsersCount", numberAttr(summary.registeredUsersCount()));
		item.put("activeUsersCount", numberAttr(summary.activeUsersCount()));
		item.put("totalRidesCount", numberAttr(summary.totalRidesCount()));
		item.put("totalCancellationsCount", numberAttr(summary.totalCancellationsCount()));
		item.put("totalExpirationsCount", numberAttr(summary.totalExpirationsCount()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static UsersSummary usersSummaryFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new UsersSummary(
				requireInt(item, "registeredUsersCount"),
				requireInt(item, "activeUsersCount"),
				requireInt(item, "totalRidesCount"),
				requireInt(item, "totalCancellationsCount"),
				requireInt(item, "totalExpirationsCount"));
	}

	public static Map<String, AttributeValue> toItem(
			PeriodType periodType, PeriodId period, UserMetrics metrics, Instant generatedAt) {
		Objects.requireNonNull(periodType, "periodType");
		Objects.requireNonNull(period, "period");
		Objects.requireNonNull(metrics, "metrics");
		Objects.requireNonNull(generatedAt, "generatedAt");
		Map<String, AttributeValue> item = new HashMap<>();
		item.put(PK, stringAttr(AnalyticsTable.usersPk(periodType, period)));
		item.put(SK, stringAttr(USER_SK_PREFIX + metrics.userId().value()));
		item.put("userId", stringAttr(metrics.userId().value()));
		item.put("role", stringAttr(metrics.role().value()));
		item.put("reservationsCount", numberAttr(metrics.reservationsCount()));
		item.put("cancellationsCount", numberAttr(metrics.cancellationsCount()));
		item.put("expirationsCount", numberAttr(metrics.expirationsCount()));
		item.put("ridesCount", numberAttr(metrics.ridesCount()));
		item.put("totalDurationSeconds", numberAttr(metrics.totalDurationSeconds()));
		item.put("totalDistanceKm", numberAttr(metrics.totalDistanceKm()));
		item.put("totalSpendEur", numberAttr(metrics.totalSpendEur()));
		item.put("isActive", AttributeValue.fromBool(metrics.isActive()));
		if (metrics.lastActivityAt() != null)
			item.put("lastActivityAt", stringAttr(metrics.lastActivityAt().toString()));
		item.put("generatedAt", stringAttr(generatedAt.toString()));
		return item;
	}

	public static UserMetrics userFromItem(Map<String, AttributeValue> item) {
		Objects.requireNonNull(item, "item");
		return new UserMetrics(
				new UserId(requireString(item, "userId")),
				Role.fromValue(requireString(item, "role")),
				requireInt(item, "reservationsCount"),
				requireInt(item, "cancellationsCount"),
				requireInt(item, "expirationsCount"),
				requireInt(item, "ridesCount"),
				requireLong(item, "totalDurationSeconds"),
				requireDouble(item, "totalDistanceKm"),
				requireDouble(item, "totalSpendEur"),
				requireBoolean(item, "isActive"),
				optionalString(item, "lastActivityAt").map(Instant::parse).orElse(null));
	}

	public static Optional<Instant> latestGeneratedAt(
			List<Map<String, AttributeValue>> items, Instant fallback) {
		Instant latest = null;
		for (Map<String, AttributeValue> item : items) {
			Optional<Instant> timestamp = optionalString(item, "generatedAt").map(Instant::parse);
			if (timestamp.isPresent() && (latest == null || timestamp.get().isAfter(latest)))
				latest = timestamp.get();
		}
		return Optional.ofNullable(latest != null ? latest : fallback);
	}

	public static Optional<String> optionalString(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.s() == null)
			return Optional.empty();
		return Optional.of(attr.s());
	}

	public static AttributeValue stringAttr(String value) {
		return AttributeValue.fromS(value);
	}

	public static AttributeValue numberAttr(long value) {
		return AttributeValue.fromN(Long.toString(value));
	}

	public static AttributeValue numberAttr(double value) {
		return AttributeValue.fromN(Double.toString(value));
	}

	private static AttributeValue mapAttr(Map<String, AttributeValue> map) {
		return AttributeValue.fromM(map);
	}

	private static String requireString(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || attr.s() == null)
			throw new IllegalStateException("Missing string attribute: " + name);
		return attr.s();
	}

	private static int requireInt(Map<String, AttributeValue> item, String name) {
		return Integer.parseInt(requireNumber(item, name));
	}

	private static long requireLong(Map<String, AttributeValue> item, String name) {
		return Long.parseLong(requireNumber(item, name));
	}

	private static double requireDouble(Map<String, AttributeValue> item, String name) {
		return Double.parseDouble(requireNumber(item, name));
	}

	private static Optional<Integer> optionalInt(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.n() == null)
			return Optional.empty();
		return Optional.of(Integer.parseInt(attr.n()));
	}

	private static Optional<Double> optionalDouble(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || Boolean.TRUE.equals(attr.nul()) || attr.n() == null)
			return Optional.empty();
		return Optional.of(Double.parseDouble(attr.n()));
	}

	private static boolean requireBoolean(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || attr.bool() == null)
			throw new IllegalStateException("Missing boolean attribute: " + name);
		return attr.bool();
	}

	private static Map<String, AttributeValue> requireMap(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || !attr.hasM())
			throw new IllegalStateException("Missing map attribute: " + name);
		return attr.m();
	}

	private static String requireNumber(Map<String, AttributeValue> item, String name) {
		AttributeValue attr = item.get(name);
		if (attr == null || attr.n() == null)
			throw new IllegalStateException("Missing number attribute: " + name);
		return attr.n();
	}
}
