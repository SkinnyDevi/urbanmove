package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.TrustedEvent;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.BalanceStatus;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandGrain;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandSlot;
import com.urbanmove.datamartsbuilder.architecture.model.marts.DemandMart.DemandThresholds;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DemandMartAggregatorTest {

	private static final Instant GENERATED_AT = Instant.parse("2026-11-10T00:00:00Z");

	@Test
	void returnsEmptyMartsWithDefaultThresholdsWhenEventsAreEmpty() {
		DemandMartAggregator.DemandPair pair = new DemandMartAggregator().aggregate(List.of(), Map.of(), GENERATED_AT);

		assertEquals(DemandGrain.ZONE_HOUR_TYPE, pair.byType().grain());
		assertEquals(DemandThresholds.DEFAULT, pair.byType().thresholds());
		assertTrue(pair.byType().items().isEmpty());

		assertEquals(DemandGrain.ZONE_HOUR, pair.zoneHourRollup().grain());
		assertEquals(DemandThresholds.DEFAULT, pair.zoneHourRollup().thresholds());
		assertTrue(pair.zoneHourRollup().items().isEmpty());
	}

	@Test
	void respectsExactHotspotAndSurplusThresholdsAcrossBothGrains() {
		List<TrustedEvent> raw = new ArrayList<>();
		// 8 vehicles in zone-a (6 BIKE, 2 SCOOTER) purchased on day -1
		for (int i = 1; i <= 6; i++) {
			raw.add(TestEvents.vehiclePurchased("p-b" + i, "2026-11-08T10:0" + i + ":00Z", "veh-b" + i, "BIKE",
					"zone-a"));
		}
		raw.add(TestEvents.vehiclePurchased("p-s1", "2026-11-08T11:00:00Z", "veh-s1", "SCOOTER", "zone-a"));
		raw.add(TestEvents.vehiclePurchased("p-s2", "2026-11-08T11:01:00Z", "veh-s2", "SCOOTER", "zone-a"));

		// Hour 08:00-09:00:
		// - BIKE: 11 signals (10 cancelled + 1 direct ride? Let's keep 4 available
		// after reservations/rides? Wait:
		// Let's check exact boundary availableAtEnd=2, signals=11 -> hotspot=true
		// (DEFICIT, deficit=1)
		// Reserve & cancel 10 times on veh-b1, then keep 4 bikes out (b1..b4) ->
		// available BIKE = 2, signals = 11)
		for (int i = 1; i <= 10; i++) {
			String min = String.format("%02d", i);
			raw.add(TestEvents.vehicleReserved("rb-" + i, "2026-11-09T08:" + min + ":00Z", "res-b" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
			raw.add(TestEvents.reservationCancelled("cb-" + i, "2026-11-09T08:" + min + ":30Z", "res-b" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
		}
		// Start 4 direct rides on b1..b4? We only need 1 direct ride if we reserve
		// b2..b4, or:
		// Let's keep 10 signals on b1 (above), plus 3 bikes reserved without cancelling
		// (Wait: that adds 3 signals = 13 > 10).
		// Even cleaner for exact boundary signals=11, available=2:
		// Do 7 reserve+cancel cycles on b1 (7 signals), then 4 direct rides on b1, b2,
		// b3, b4 (4 signals, total = 11, available = 2)!
		raw.clear();
		for (int i = 1; i <= 6; i++) {
			raw.add(TestEvents.vehiclePurchased("p-b" + i, "2026-11-08T10:0" + i + ":00Z", "veh-b" + i, "BIKE",
					"zone-a"));
		}
		raw.add(TestEvents.vehiclePurchased("p-s1", "2026-11-08T11:00:00Z", "veh-s1", "SCOOTER", "zone-a"));
		raw.add(TestEvents.vehiclePurchased("p-s2", "2026-11-08T11:01:00Z", "veh-s2", "SCOOTER", "zone-a"));

		for (int i = 1; i <= 7; i++) {
			String min = String.format("%02d", i);
			raw.add(TestEvents.vehicleReserved("rb-" + i, "2026-11-09T08:" + min + ":00Z", "res-b" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
			raw.add(TestEvents.reservationCancelled("cb-" + i, "2026-11-09T08:" + min + ":30Z", "res-b" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
		}
		for (int i = 1; i <= 4; i++) {
			String ts = "2026-11-09T08:2" + i + ":00Z";
			raw.add(TestEvents.rideStarted("sb-" + i, ts, "ride-b" + i, "veh-b" + i, "BIKE", "usr-1", null, "zone-a",
					ts));
		}
		// In same hour 08:00, SCOOTER has 0 signals and 2 available -> BALANCED
		// In hour 09:00, return b1..b4 to zone-a -> BIKE available = 6, signals = 0 ->
		// SURPLUS (surplusAmount=0); rollup = 8 -> SURPLUS (surplusAmount=2)
		for (int i = 1; i <= 4; i++) {
			raw.add(TestEvents.rideFinished(
					"fb-" + i,
					"2026-11-09T09:1" + i + ":00Z",
					"ride-b" + i,
					"veh-b" + i,
					"BIKE",
					"usr-1",
					"zone-a",
					"zone-a",
					"2026-11-09T08:2" + i + ":00Z",
					"2026-11-09T09:1" + i + ":00Z",
					3000,
					2.5,
					3.0));
		}

		// Hour 10:00: exact boundary signals = 10, available = 2 -> NOT hotspot
		// (requires signals > 10)
		for (int i = 1; i <= 6; i++) {
			String min = String.format("%02d", i);
			raw.add(TestEvents.vehicleReserved("r10-" + i, "2026-11-09T10:" + min + ":00Z", "res-10-" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
			raw.add(TestEvents.reservationCancelled("c10-" + i, "2026-11-09T10:" + min + ":30Z", "res-10-" + i,
					"veh-b1", "BIKE", "usr-1", "zone-a"));
		}
		for (int i = 1; i <= 4; i++) {
			String ts = "2026-11-09T10:2" + i + ":00Z";
			raw.add(TestEvents.rideStarted("s10-" + i, ts, "ride-10-" + i, "veh-b" + i, "BIKE", "usr-1", null, "zone-a",
					ts));
		}

		// Hour 11:00: return b1 so BIKE available = 3; do 11 reserve+cancel on b1 ->
		// available = 3, signals = 11 -> NOT hotspot (requires available < 3)
		raw.add(TestEvents.rideFinished(
				"fb11-1", "2026-11-09T11:01:00Z", "ride-10-1", "veh-b1", "BIKE", "usr-1",
				"zone-a", "zone-a", "2026-11-09T10:21:00Z", "2026-11-09T11:01:00Z", 2400, 1.5, 2.0));
		for (int i = 1; i <= 11; i++) {
			String min = String.format("%02d", i + 5);
			raw.add(TestEvents.vehicleReserved("r11-" + i, "2026-11-09T11:" + min + ":00Z", "res-11-" + i, "veh-b1",
					"BIKE", "usr-1", "zone-a"));
			raw.add(TestEvents.reservationCancelled("c11-" + i, "2026-11-09T11:" + min + ":30Z", "res-11-" + i,
					"veh-b1", "BIKE", "usr-1", "zone-a"));
		}

		DemandMartAggregator.DemandPair pair = new DemandMartAggregator()
				.aggregate(EventOrdering.sort(raw), Map.of(), GENERATED_AT);

		// First operational hour must be 08:00 (not day -1 purchase hour)
		assertEquals(Instant.parse("2026-11-09T08:00:00Z"), pair.byType().items().getFirst().start());

		DemandSlot bikeH08 = slot(pair.byType(), "2026-11-09T08:00:00Z", "zone-a", VehicleType.BIKE);
		assertEquals(2, bikeH08.availableAtEnd());
		assertEquals(11, bikeH08.demandSignals());
		assertEquals(7, bikeH08.reservationsCount());
		assertEquals(4, bikeH08.directRidesCount());
		assertTrue(bikeH08.hotspot());
		assertEquals(BalanceStatus.DEFICIT, bikeH08.balanceStatus());
		assertEquals(1, bikeH08.deficitAmount());
		assertEquals(0, bikeH08.surplusAmount());

		DemandSlot rollupH08 = slot(pair.zoneHourRollup(), "2026-11-09T08:00:00Z", "zone-a", null);
		assertEquals(4, rollupH08.availableAtEnd()); // 2 BIKE + 2 SCOOTER
		assertEquals(11, rollupH08.demandSignals());
		assertFalse(rollupH08.hotspot());
		assertEquals(BalanceStatus.BALANCED, rollupH08.balanceStatus());

		DemandSlot bikeH09 = slot(pair.byType(), "2026-11-09T09:00:00Z", "zone-a", VehicleType.BIKE);
		assertEquals(6, bikeH09.availableAtEnd());
		assertEquals(BalanceStatus.SURPLUS, bikeH09.balanceStatus());
		assertEquals(0, bikeH09.surplusAmount());

		DemandSlot rollupH09 = slot(pair.zoneHourRollup(), "2026-11-09T09:00:00Z", "zone-a", null);
		assertEquals(8, rollupH09.availableAtEnd());
		assertEquals(BalanceStatus.SURPLUS, rollupH09.balanceStatus());
		assertEquals(2, rollupH09.surplusAmount());

		DemandSlot bikeH10 = slot(pair.byType(), "2026-11-09T10:00:00Z", "zone-a", VehicleType.BIKE);
		assertEquals(2, bikeH10.availableAtEnd());
		assertEquals(10, bikeH10.demandSignals());
		assertFalse(bikeH10.hotspot());
		assertEquals(BalanceStatus.BALANCED, bikeH10.balanceStatus());

		DemandSlot bikeH11 = slot(pair.byType(), "2026-11-09T11:00:00Z", "zone-a", VehicleType.BIKE);
		assertEquals(3, bikeH11.availableAtEnd());
		assertEquals(11, bikeH11.demandSignals());
		assertFalse(bikeH11.hotspot());
		assertEquals(BalanceStatus.BALANCED, bikeH11.balanceStatus());
	}

	@Test
	void relocationAndCrossZoneRidesAndDeferredBatteryLowShiftZoneAvailability() {
		List<TrustedEvent> events = EventOrdering.sort(List.of(
				TestEvents.vehiclePurchased("e1", "2026-11-09T07:00:00Z", "veh-1", "BIKE", "zone-a"),
				TestEvents.vehiclePurchased("e2", "2026-11-09T07:01:00Z", "veh-2", "BIKE", "zone-a"),
				// veh-1 rides from zone-a to zone-b with deferred low battery
				TestEvents.rideStarted("e3", "2026-11-09T08:00:00Z", "ride-1", "veh-1", "BIKE", "usr-1", null, "zone-a",
						"2026-11-09T08:00:00Z"),
				TestEvents.vehicleBatteryLow("e4", "2026-11-09T08:10:00Z", "veh-1", "BIKE", "zone-a"),
				TestEvents.rideFinished("e5", "2026-11-09T08:30:00Z", "ride-1", "veh-1", "BIKE", "usr-1",
						"zone-a", "zone-b", "2026-11-09T08:00:00Z", "2026-11-09T08:30:00Z", 1800, 3.0, 2.5),
				// veh-2 is reserved in zone-a, gets battery low while reserved, then
				// reservation expires -> LOW_BATTERY
				TestEvents.vehicleReserved("e6", "2026-11-09T08:05:00Z", "res-2", "veh-2", "BIKE", "usr-2", "zone-a"),
				TestEvents.vehicleBatteryLow("e7", "2026-11-09T08:12:00Z", "veh-2", "BIKE", "zone-a"),
				TestEvents.reservationExpired("e8", "2026-11-09T08:20:00Z", "res-2", "veh-2", "BIKE", "usr-2",
						"zone-a"),
				// Both are withdrawn, returned to service in zone-a, then veh-1 is relocated to
				// zone-b
				TestEvents.vehicleWithdrawn("e9", "2026-11-09T09:00:00Z", "veh-1", "BIKE", "mnt-1", "LOW_BATTERY",
						"zone-b"),
				TestEvents.vehicleReturned("e10", "2026-11-09T09:30:00Z", "veh-1", "BIKE", "mnt-1", List.of("RECHARGE"),
						"zone-a", 1800),
				TestEvents.relocationCompleted("e11", "2026-11-09T10:00:00Z", "rel-1", "zone-a", "zone-b", "BIKE",
						List.of("veh-1"), "2026-11-09T09:40:00Z", "2026-11-09T10:00:00Z", 0)));

		DemandMartAggregator.DemandPair pair = new DemandMartAggregator().aggregate(events, Map.of(), GENERATED_AT);

		// At 08:00: veh-1 is LOW_BATTERY in zone-b, veh-2 is LOW_BATTERY in zone-a -> 0
		// available in both
		assertEquals(0, slot(pair.byType(), "2026-11-09T08:00:00Z", "zone-a", VehicleType.BIKE).availableAtEnd());
		assertEquals(0, slot(pair.byType(), "2026-11-09T08:00:00Z", "zone-b", VehicleType.BIKE).availableAtEnd());

		// At 09:00: veh-1 returned to service in zone-a
		assertEquals(1, slot(pair.byType(), "2026-11-09T09:00:00Z", "zone-a", VehicleType.BIKE).availableAtEnd());
		assertEquals(0, slot(pair.byType(), "2026-11-09T09:00:00Z", "zone-b", VehicleType.BIKE).availableAtEnd());

		// At 10:00: veh-1 relocated from zone-a to zone-b
		assertEquals(0, slot(pair.byType(), "2026-11-09T10:00:00Z", "zone-a", VehicleType.BIKE).availableAtEnd());
		assertEquals(1, slot(pair.byType(), "2026-11-09T10:00:00Z", "zone-b", VehicleType.BIKE).availableAtEnd());
	}

	private static DemandSlot slot(DemandMart mart, String hourIso, String zoneId, VehicleType type) {
		Instant hour = Instant.parse(hourIso);
		ZoneId targetZone = new ZoneId(zoneId);
		return mart.items().stream()
				.filter(s -> s.start().equals(hour)
						&& s.zoneId().equals(targetZone)
						&& (type == null ? s.vehicleType() == null : type.equals(s.vehicleType())))
				.findFirst()
				.orElseThrow();
	}
}
