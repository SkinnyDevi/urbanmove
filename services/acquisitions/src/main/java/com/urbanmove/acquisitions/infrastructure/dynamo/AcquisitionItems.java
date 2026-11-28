package com.urbanmove.acquisitions.infrastructure.dynamo;

import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.n;
import static com.urbanmove.acquisitions.infrastructure.dynamo.DynamoItems.s;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_PK;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.GSI1_SK;
import static com.urbanmove.acquisitions.infrastructure.dynamo.AcquisitionTable.PK;

import com.urbanmove.acquisitions.domain.Acquisition;
import com.urbanmove.acquisitions.domain.AcquisitionId;
import com.urbanmove.acquisitions.domain.Money;
import com.urbanmove.acquisitions.domain.Purchase;
import com.urbanmove.acquisitions.domain.VehicleId;
import com.urbanmove.acquisitions.domain.VehicleType;
import com.urbanmove.acquisitions.domain.ZoneId;
import com.urbanmove.acquisitions.infrastructure.events.EventEnvelopes;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Conversión entre una compra y su elemento de DynamoDB. */
final class AcquisitionItems {

    private AcquisitionItems() {
    }

    static String sortKey(Acquisition.Snapshot a) {
        return EventEnvelopes.timestamp(a.registeredAt()) + "#" + a.acquisitionId().value();
    }

    static Map<String, AttributeValue> toItem(Acquisition acquisition) {
        Acquisition.Snapshot a = acquisition.snapshot();
        Purchase p = a.purchase();
        Map<String, AttributeValue> item = new HashMap<>();
        item.put(PK, s(AcquisitionTable.acquisitionKey(a.acquisitionId().value())));
        item.put(GSI1_PK, s(AcquisitionTable.ACQUISITIONS_PARTITION));
        item.put(GSI1_SK, s(sortKey(a)));
        item.put("acquisitionId", s(a.acquisitionId().value()));
        item.put("vehicleType", s(p.vehicleType().name()));
        item.put("model", s(p.model()));
        item.put("quantity", n(p.quantity()));
        item.put("purchaseDate", s(p.purchaseDate().toString()));
        item.put("initialZoneId", s(p.initialZone().value()));
        item.put("vehicleIds", AttributeValue.fromL(a.vehicleIds().stream().map(v -> s(v.value())).toList()));
        item.put("registeredBy", s(a.registeredBy()));
        item.put("registeredAt", s(a.registeredAt().toString()));
        if (p.unitPrice() != null) {
            item.put("unitPrice", AttributeValue.fromN(p.unitPrice().amount().toPlainString()));
        }
        if (p.supplier() != null) {
            item.put("supplier", s(p.supplier()));
        }
        return item;
    }

    static Acquisition toAcquisition(Map<String, AttributeValue> item) {
        AttributeValue price = item.get("unitPrice");
        AttributeValue supplier = item.get("supplier");
        Purchase purchase = new Purchase(VehicleType.valueOf(item.get("vehicleType").s()), item.get("model").s(),
                Integer.parseInt(item.get("quantity").n()), LocalDate.parse(item.get("purchaseDate").s()),
                price == null ? null : new Money(new BigDecimal(price.n()), Money.EUR),
                new ZoneId(item.get("initialZoneId").s()), supplier == null ? null : supplier.s());
        return Acquisition.rehydrate(new Acquisition.Snapshot(new AcquisitionId(item.get("acquisitionId").s()), purchase,
                item.get("vehicleIds").l().stream().map(v -> new VehicleId(v.s())).toList(),
                item.get("registeredBy").s(), Instant.parse(item.get("registeredAt").s())));
    }
}
