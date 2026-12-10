package com.urbanmove.analytics.infrastructure.in.http;

import com.fasterxml.jackson.annotation.JsonInclude;

import com.urbanmove.analytics.architecture.model.demand.DemandSlot;
import com.urbanmove.analytics.architecture.model.demand.DemandThresholds;
import com.urbanmove.analytics.architecture.model.demand.DemandView;

import java.util.List;

/** DTO de respuesta JSON para `GET /analytics/datamarts/demand` conforme a `dm_demand.yaml`. */
public record DemandDataMartResponse(
        String mart,
        String grain,
        String generatedAt,
        ThresholdsDto thresholds,
        List<DemandSlotDto> items) {

    public static DemandDataMartResponse from(DemandView view) {
        return new DemandDataMartResponse(
                "dm_demand",
                view.grain().name(),
                view.generatedAt().toString(),
                ThresholdsDto.from(view.thresholds()),
                view.items().stream().map(DemandSlotDto::from).toList());
    }

    public record ThresholdsDto(
            int hotspotMaxAvailable,
            int hotspotMinSignals,
            int surplusMinAvailable) {

        static ThresholdsDto from(DemandThresholds t) {
            return new ThresholdsDto(t.hotspotMaxAvailable(), t.hotspotMinSignals(), t.surplusMinAvailable());
        }
    }

    public record TimeSlotDto(String start, String end) {
    }

    public record DemandSlotDto(
            TimeSlotDto timeSlot,
            String zoneId,
            String vehicleType,
            int availableAtEnd,
            int demandSignals,
            int reservationsCount,
            int directRidesCount,
            boolean hotspot,
            String balanceStatus,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer deficitAmount,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer surplusAmount) {

        static DemandSlotDto from(DemandSlot slot) {
            return new DemandSlotDto(
                    new TimeSlotDto(slot.timeSlot().start().toString(), slot.timeSlot().end().toString()),
                    slot.zoneId().value(),
                    slot.vehicleType() != null ? slot.vehicleType().name() : null,
                    slot.availableAtEnd(),
                    slot.demandSignals(),
                    slot.reservationsCount(),
                    slot.directRidesCount(),
                    slot.hotspot(),
                    slot.balanceStatus().name(),
                    slot.deficitAmount(),
                    slot.surplusAmount());
        }
    }
}
