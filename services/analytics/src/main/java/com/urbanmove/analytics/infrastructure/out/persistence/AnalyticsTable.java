package com.urbanmove.analytics.infrastructure.out.persistence;

import com.urbanmove.analytics.architecture.model.common.PeriodId;
import com.urbanmove.analytics.architecture.model.common.PeriodType;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.GlobalSecondaryIndex;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.Projection;
import software.amazon.awssdk.services.dynamodb.model.ProjectionType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/**
 * Diseño y creación local de la tabla DynamoDB `urbanmove-analytics` (ADR-001,
 * ADR-005 y docs/datamarts/README.md §4).
 */
public final class AnalyticsTable {

	public static final String PK = "pk";
	public static final String SK = "sk";
	public static final String GSI1_NAME = "gsi1";
	public static final String GSI1_PK = "gsi1pk";
	public static final String GSI1_SK = "gsi1sk";
	public static final String FLEET_CURRENT_PK = "DM_FLEET#CURRENT";

	private static final Logger log = LoggerFactory.getLogger(AnalyticsTable.class);
	private static final DateTimeFormatter UTC_ISO_MILLIS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
			.withZone(ZoneOffset.UTC);
	private static final Duration SETUP_TIMEOUT = Duration.ofSeconds(60);

	private AnalyticsTable() {
	}

	public static String summaryPk(PeriodType periodType, PeriodId period) {
		return "DM_SUMMARY#" + periodType.name() + "#" + period.value();
	}

	public static String usersPk(PeriodType periodType, PeriodId period) {
		return "DM_USERS#" + periodType.name() + "#" + period.value();
	}

	public static String reservationsPk(PeriodType periodType, PeriodId period) {
		return "DM_RESERVATIONS#" + periodType.name() + "#" + period.value();
	}

	public static String ridesPk(PeriodType periodType, PeriodId period) {
		return "DM_RIDES#" + periodType.name() + "#" + period.value();
	}

	public static String maintenancePk(PeriodType periodType, PeriodId period) {
		return "DM_MAINTENANCE#" + periodType.name() + "#" + period.value();
	}

	public static String operationsPk(PeriodType periodType, PeriodId period) {
		return "DM_OPERATIONS#" + periodType.name() + "#" + period.value();
	}

	public static String formatUtcMillis(Instant instant) {
		return UTC_ISO_MILLIS.format(instant);
	}

	public static String demandHourPk(Instant hourStart) {
		return "DM_DEMAND#HOUR#" + formatUtcMillis(hourStart);
	}

	public static String demandHotspotsPk(Instant hourStart) {
		return "DM_DEMAND#HOTSPOTS#" + formatUtcMillis(hourStart);
	}

	public static String latestPeriodPk(PeriodType periodType) {
		return "META#LATEST_PERIOD#" + periodType.name();
	}

	public static void createIfMissing(DynamoDbClient dynamo, String tableName) {
		Objects.requireNonNull(dynamo, "dynamo");
		Objects.requireNonNull(tableName, "tableName");
		try {
			dynamo.describeTable(request -> request.tableName(tableName)
					.overrideConfiguration(config -> config.apiCallTimeout(SETUP_TIMEOUT)));
			return;
		} catch (ResourceNotFoundException notFound) {
		}

		try {
			dynamo.createTable(request -> request
					.tableName(tableName)
					.billingMode(BillingMode.PAY_PER_REQUEST)
					.attributeDefinitions(
							stringAttribute(PK),
							stringAttribute(SK),
							stringAttribute(GSI1_PK),
							stringAttribute(GSI1_SK))
					.keySchema(
							KeySchemaElement.builder().attributeName(PK).keyType(KeyType.HASH).build(),
							KeySchemaElement.builder().attributeName(SK).keyType(KeyType.RANGE).build())
					.globalSecondaryIndexes(buildGsi1())
					.overrideConfiguration(config -> config.apiCallTimeout(SETUP_TIMEOUT)));
		} catch (ResourceInUseException alreadyCreated) {
		}

		dynamo.waiter().waitUntilTableExists(request -> request.tableName(tableName));
		log.atInfo().addKeyValue("table", tableName).log("DynamoDB table created");
	}

	private static AttributeDefinition stringAttribute(String name) {
		return AttributeDefinition.builder().attributeName(name).attributeType(ScalarAttributeType.S).build();
	}

	private static GlobalSecondaryIndex buildGsi1() {
		return GlobalSecondaryIndex.builder()
				.indexName(GSI1_NAME)
				.keySchema(
						KeySchemaElement.builder().attributeName(GSI1_PK).keyType(KeyType.HASH).build(),
						KeySchemaElement.builder().attributeName(GSI1_SK).keyType(KeyType.RANGE).build())
				.projection(Projection.builder().projectionType(ProjectionType.ALL).build())
				.build();
	}
}
