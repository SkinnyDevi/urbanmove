package com.urbanmove.datamartsbuilder.architecture.model.common;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.regex.Pattern;


import com.urbanmove.datamartsbuilder.architecture.model.ParseResult;

/** Clave de periodo normalizada para los Data Marts (DAY, WEEK, MONTH, ALL). */
public record PeriodKey(PeriodType periodType, String period) {

    private static final Pattern DAY_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern WEEK_PATTERN = Pattern.compile("^\\d{4}-W\\d{2}$");
    private static final Pattern MONTH_PATTERN = Pattern.compile("^\\d{4}-\\d{2}$");
    private static final PeriodKey ALL_KEY = new PeriodKey(PeriodType.ALL, "ALL");

    public PeriodKey {
        if (validate(periodType, period) instanceof ParseResult.Invalid<String> invalid) {
            throw new IllegalArgumentException("Invalid periodKey: " + invalid.reason());
        }

        period = period.trim();
    }

    public static PeriodKey all() {
        return ALL_KEY;
    }

    public static PeriodKey forInstant(PeriodType periodType, Instant instant) {
        if (periodType == null) {
            throw new IllegalArgumentException("periodType must not be null");
        }

        if (instant == null) {
            throw new IllegalArgumentException("instant must not be null");
        }

        if (periodType == PeriodType.ALL) {
            return ALL_KEY;
        }

        ZonedDateTime utc = instant.atZone(ZoneOffset.UTC);
        return switch (periodType) {
            case DAY -> new PeriodKey(
                    PeriodType.DAY,
                    String.format("%04d-%02d-%02d", utc.getYear(), utc.getMonthValue(), utc.getDayOfMonth()));
            case WEEK -> new PeriodKey(
                    PeriodType.WEEK,
                    String.format(
                            "%04d-W%02d",
                            utc.get(IsoFields.WEEK_BASED_YEAR),
                            utc.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)));
            case MONTH -> new PeriodKey(
                    PeriodType.MONTH,
                    String.format("%04d-%02d", utc.getYear(), utc.getMonthValue()));
            case ALL -> ALL_KEY;
        };
    }

    public static ParseResult<PeriodKey> parse(PeriodType periodType, String rawPeriod) {
        return switch (validate(periodType, rawPeriod)) {
            case ParseResult.Valid<String> valid -> new ParseResult.Valid<>(new PeriodKey(periodType, valid.value()));
            case ParseResult.Invalid<String> invalid -> new ParseResult.Invalid<>(invalid.reason());
        };
    }

    private static ParseResult<String> validate(PeriodType periodType, String rawPeriod) {
        if (periodType == null) {
            return new ParseResult.Invalid<>("periodType must not be null");
        }

        if (rawPeriod == null || rawPeriod.isBlank()) {
            return new ParseResult.Invalid<>("period must not be blank");
        }
        
		String trimmed = rawPeriod.trim();
        boolean valid = switch (periodType) {
            case DAY -> DAY_PATTERN.matcher(trimmed).matches();
            case WEEK -> WEEK_PATTERN.matcher(trimmed).matches();
            case MONTH -> MONTH_PATTERN.matcher(trimmed).matches();
            case ALL -> "ALL".equals(trimmed);
        };

        if (!valid) {
            return new ParseResult.Invalid<>("period format does not match " + periodType);
        }
        
		return new ParseResult.Valid<>(trimmed);
    }
}
