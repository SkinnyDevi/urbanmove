package com.urbanmove.datamartsbuilder.architecture.usecases.build;

import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceReason;
import com.urbanmove.datamartsbuilder.architecture.model.common.MaintenanceWork;
import com.urbanmove.datamartsbuilder.architecture.model.common.MoneyEur;
import com.urbanmove.datamartsbuilder.architecture.model.common.RelocationStrategy;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserId;
import com.urbanmove.datamartsbuilder.architecture.model.common.UserRole;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleId;
import com.urbanmove.datamartsbuilder.architecture.model.common.VehicleType;
import com.urbanmove.datamartsbuilder.architecture.model.common.ZoneId;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Lectura tipada en Java puro sobre los mapas payload de TrustedEvent. */
final class PayloadReader {

    private PayloadReader() {
    }

    static String requiredString(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("Missing or blank payload field: " + key);
        }

        return text.trim();
    }

    static String optionalString(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) {
            return null;
        }

        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }

        return text.trim();
    }

    static Instant requiredInstant(Map<String, Object> payload, String key) {
        return Instant.parse(requiredString(payload, key));
    }

    static long requiredLong(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }

        if (value instanceof String text && !text.isBlank()) {
            return Long.parseLong(text.trim());
        }

        throw new IllegalArgumentException("Missing or invalid integer payload field: " + key);
    }

    static int requiredInt(Map<String, Object> payload, String key) {
        return Math.toIntExact(requiredLong(payload, key));
    }

    static Double optionalDouble(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (value == null) {
            return null;
        }

        if (value instanceof Number number) {
            return number.doubleValue();
        }

        if (value instanceof String text && !text.isBlank()) {
            return Double.parseDouble(text.trim());
        }

        throw new IllegalArgumentException("Invalid numeric payload field: " + key);
    }

    static List<String> requiredStringList(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("Missing or invalid list payload field: " + key);
        }

        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof String text && !text.isBlank()) {
                result.add(text.trim());
            }
        }

        return result;
    }

    static MoneyEur moneyEur(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Missing money object payload field: " + key);
        }

        Object amountRaw = map.get("amount");
        if (amountRaw instanceof BigDecimal bd) {
            return new MoneyEur(bd);
        }

        if (amountRaw instanceof Number number) {
            return new MoneyEur(BigDecimal.valueOf(number.doubleValue()));
        }

        if (amountRaw instanceof String text && !text.isBlank()) {
            return new MoneyEur(new BigDecimal(text.trim()));
        }

        throw new IllegalArgumentException("Missing money amount in payload field: " + key);
    }

    static VehicleId vehicleId(Map<String, Object> payload, String key) {
        return new VehicleId(requiredString(payload, key));
    }

    static UserId userId(Map<String, Object> payload, String key) {
        return new UserId(requiredString(payload, key));
    }

    static ZoneId zoneId(Map<String, Object> payload, String key) {
        return new ZoneId(requiredString(payload, key));
    }

    static VehicleType vehicleType(Map<String, Object> payload, String key) {
        return switch (VehicleType.parse(requiredString(payload, key))) {
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Valid<VehicleType> v -> v.value();
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Invalid<VehicleType> inv ->
                    throw new IllegalArgumentException("Invalid vehicleType: " + inv.reason());
        };
    }

    static UserRole userRole(Map<String, Object> payload, String key) {
        return switch (UserRole.parse(requiredString(payload, key))) {
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Valid<UserRole> v -> v.value();
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Invalid<UserRole> inv ->
                    throw new IllegalArgumentException("Invalid userRole: " + inv.reason());
        };
    }

    static RelocationStrategy relocationStrategy(Map<String, Object> payload, String key) {
        return switch (RelocationStrategy.parse(requiredString(payload, key))) {
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Valid<RelocationStrategy> v -> v.value();
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Invalid<RelocationStrategy> inv ->
                    throw new IllegalArgumentException("Invalid relocationStrategy: " + inv.reason());
        };
    }

    static MaintenanceReason maintenanceReason(Map<String, Object> payload, String key) {
        return switch (MaintenanceReason.parse(requiredString(payload, key))) {
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Valid<MaintenanceReason> v -> v.value();
            case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Invalid<MaintenanceReason> inv ->
                    throw new IllegalArgumentException("Invalid maintenanceReason: " + inv.reason());
        };
    }

    static List<MaintenanceWork> maintenanceWorkList(Map<String, Object> payload, String key) {
        List<String> rawList = requiredStringList(payload, key);
        List<MaintenanceWork> works = new ArrayList<>(rawList.size());
        for (String raw : rawList) {
            switch (MaintenanceWork.parse(raw)) {
                case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Valid<MaintenanceWork> v ->
                        works.add(v.value());
                case com.urbanmove.datamartsbuilder.architecture.model.ParseResult.Invalid<MaintenanceWork> inv ->
                        throw new IllegalArgumentException("Invalid maintenanceWork: " + inv.reason());
            }
        }
		
        return works;
    }
}
