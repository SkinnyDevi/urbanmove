package com.urbanmove.acquisitions.interfaces.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urbanmove.acquisitions.application.CommandResult;
import com.urbanmove.acquisitions.application.GetAcquisitionUseCase;
import com.urbanmove.acquisitions.application.ListAcquisitionsUseCase;
import com.urbanmove.acquisitions.application.RegisterAcquisitionCommand;
import com.urbanmove.acquisitions.application.RegisterAcquisitionUseCase;
import com.urbanmove.acquisitions.application.port.AcquisitionPage;
import com.urbanmove.acquisitions.domain.InvalidAcquisitionException;
import com.urbanmove.acquisitions.domain.Money;
import com.urbanmove.acquisitions.domain.Purchase;
import com.urbanmove.acquisitions.domain.VehicleType;
import com.urbanmove.acquisitions.domain.ZoneId;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;

/** Rutas REST de acquisitions.yaml: registrar una compra, listarlas y ver una. */
public final class AcquisitionHandlers {
    private static final Set<String> FIELDS = Set.of("vehicleType", "model", "quantity", "purchaseDate", "unitPrice",
            "initialZoneId", "supplier");

    private final RegisterAcquisitionUseCase register;
    private final ListAcquisitionsUseCase list;
    private final GetAcquisitionUseCase get;
    private final RequestParser parser;

    public AcquisitionHandlers(RegisterAcquisitionUseCase register, ListAcquisitionsUseCase list,
                               GetAcquisitionUseCase get, ObjectMapper json) {
        this.register = Objects.requireNonNull(register);
        this.list = Objects.requireNonNull(list);
        this.get = Objects.requireNonNull(get);
        this.parser = new RequestParser(json);
    }

    public void registerAcquisition(Context ctx) {
        String key = RequestParser.idempotencyKey(ctx);
        RequestParser.Body body = parser.body(ctx, FIELDS);
        VehicleType type = body.required("vehicleType", RequestParser.enumValue(VehicleType.class));
        String model = body.required("model", RequestParser.text(1, Purchase.MAX_TEXT));
        int quantity = body.requiredInteger("quantity", 1, Purchase.MAX_QUANTITY);
        LocalDate date = body.required("purchaseDate", LocalDate::parse);
        Money price = body.optionalObject("unitPrice", AcquisitionHandlers::money);
        ZoneId zone = body.required("initialZoneId", ZoneId::new);
        String supplier = body.optional("supplier", RequestParser.text(1, Purchase.MAX_TEXT));
        body.validate();
        Purchase purchase;
        try {
            purchase = new Purchase(type, model, quantity, date, price, zone, supplier);
        } catch (InvalidAcquisitionException e) {
            throw ApiProblem.validation("body", e.getMessage());
        }
        CommandResult result;
        try {
            result = register.execute(new RegisterAcquisitionCommand(key, RequestContext.correlationId(ctx),
                    RequestContext.bearer(ctx), purchase, RequestContext.userId(ctx)));
        } catch (InvalidAcquisitionException e) {
            throw ApiProblem.validation("purchaseDate", e.getMessage());
        }
        if (!result.replayed()) {
            ctx.header("Location", "/acquisitions/" + result.acquisition().acquisitionId().value());
        }
        ctx.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .json(AcquisitionResponse.from(result.acquisition()));
    }

    public void listAcquisitions(Context ctx) {
        int limit;
        try {
            String value = ctx.queryParam("limit");
            limit = value == null ? AcquisitionPage.DEFAULT_LIMIT : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw ApiProblem.validation("limit", "must be an integer");
        }
        AcquisitionPage page = list.execute(limit, ctx.queryParam("cursor"));
        ctx.json(new AcquisitionResponse.Page(page.items().stream().map(AcquisitionResponse::from).toList(),
                page.nextCursor()));
    }

    public void getAcquisition(Context ctx) {
        ctx.json(AcquisitionResponse.from(get.execute(RequestContext.acquisitionId(ctx))));
    }

    private static Money money(JsonNode node) {
        if (!node.isObject() || node.size() != 2 || !node.path("amount").isNumber()) {
            throw new IllegalArgumentException("must be {amount, currency}");
        }
        return new Money(new BigDecimal(node.get("amount").asText()), node.path("currency").asText());
    }
}
