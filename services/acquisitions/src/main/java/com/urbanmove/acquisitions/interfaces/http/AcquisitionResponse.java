package com.urbanmove.acquisitions.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.Money;
import com.urbanmove.acquisitions.domain.Purchase;
import com.urbanmove.acquisitions.domain.VehicleId;
import java.math.BigDecimal;
import java.util.List;

/** DTO de salida: esquema Acquisition de docs/contracts/openapi/acquisitions.yaml. */
public record AcquisitionResponse(String acquisitionId, String vehicleType, String model, int quantity,
                                  String purchaseDate, @JsonInclude(JsonInclude.Include.NON_NULL) Price unitPrice,
                                  String initialZoneId, String supplier, List<String> vehicleIds, String registeredBy,
                                  String registeredAt) {

    public record Price(BigDecimal amount, String currency) {
        static Price from(Money money) {
            return money == null ? null : new Price(money.amount(), money.currency());
        }
    }

    public record Page(List<AcquisitionResponse> items, String nextCursor) {
    }

    public static AcquisitionResponse from(Acquisition acquisition) {
        Acquisition.Snapshot a = acquisition.snapshot();
        Purchase p = a.purchase();
        return new AcquisitionResponse(a.acquisitionId().value(), p.vehicleType().name(), p.model(), p.quantity(),
                p.purchaseDate().toString(), Price.from(p.unitPrice()), p.initialZone().value(), p.supplier(),
                a.vehicleIds().stream().map(VehicleId::value).toList(), a.registeredBy(), a.registeredAt().toString());
    }
}
