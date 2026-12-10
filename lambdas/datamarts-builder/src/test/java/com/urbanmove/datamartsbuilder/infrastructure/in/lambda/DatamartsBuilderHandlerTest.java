package com.urbanmove.datamartsbuilder.infrastructure.in.lambda;

import com.urbanmove.datamartsbuilder.architecture.ports.in.build.BuildDataMarts;
import com.urbanmove.datamartsbuilder.infrastructure.logging.JsonLogEncoder;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

final class DatamartsBuilderHandlerTest {

    @Test
    void dispatchesDirectS3ObjectCreatedEventWithUrlDecodedKeysAndFiltersNonAnalyticsKeys() {
        RecordingBuildDataMarts useCase = new RecordingBuildDataMarts(new BuildDataMarts.Result(3, 2, 1, 0));
        DatamartsBuilderHandler handler = new DatamartsBuilderHandler(useCase, Duration.ofSeconds(15));

        Map<String, Object> s3Event = Map.of(
                "correlationId", "corr-s3-001",
                "Records", List.of(
                        Map.of(
                                "eventSource", "aws:s3",
                                "s3", Map.of("object", Map.of(
                                        "key", "trusted/event_type%3DVehicleReserved/year%3D2026/month%3D11/day%3D09/events.jsonl"))),
                        Map.of(
                                "eventSource", "aws:s3",
                                "s3", Map.of("object", Map.of(
                                        "key", "curated/domain%3Ddemand/events/year%3D2026/month%3D11/day%3D09/evt.jsonl"))),
                        Map.of(
                                "eventSource", "aws:s3",
                                "s3", Map.of("object", Map.of(
                                        "key", "raw/year%3D2026/month%3D11/day%3D09/source%3Dreservations/events.jsonl"))),
                        Map.of(
                                "eventSource", "aws:s3",
                                "s3", Map.of("object", Map.of(
                                        "key", "curated/domain%3Ddemand/latest.json")))));

        Map<String, Object> response = handler.handleRequest(s3Event, null);

        assertEquals("OK", response.get("status"));
        assertEquals("incremental", response.get("mode"));
        assertEquals("corr-s3-001", response.get("correlationId"));
        assertEquals(2, response.get("eventsProcessed"));
        assertEquals(1, response.get("duplicateEventsIgnored"));
        assertNull(MDC.get(JsonLogEncoder.CORRELATION_ID));

        var command = assertInstanceOf(BuildDataMarts.Command.IncrementalFromKeys.class, useCase.commands.getFirst());
        assertEquals(
                List.of(
                        "trusted/event_type=VehicleReserved/year=2026/month=11/day=09/events.jsonl",
                        "curated/domain=demand/events/year=2026/month=11/day=09/evt.jsonl"),
                command.objectKeys());
    }

    @Test
    void dispatchesSqsWrappedS3Notification() {
        RecordingBuildDataMarts useCase = new RecordingBuildDataMarts(new BuildDataMarts.Result(1, 1, 0, 0));
        DatamartsBuilderHandler handler = new DatamartsBuilderHandler(useCase, Duration.ofSeconds(15));

        String s3Body = """
                {"Records":[{"eventSource":"aws:s3","s3":{"object":{"key":"trusted/event_type%3DRideFinished/year%3D2026/month%3D11/day%3D09/batch.jsonl"}}}]}
                """;
        Map<String, Object> sqsEvent = Map.of(
                "Records", List.of(Map.of("eventSource", "aws:sqs", "body", s3Body)));

        Map<String, Object> response = handler.handleRequest(sqsEvent, null);

        assertEquals("incremental", response.get("mode"));
        var command = assertInstanceOf(BuildDataMarts.Command.IncrementalFromKeys.class, useCase.commands.getFirst());
        assertEquals(
                List.of("trusted/event_type=RideFinished/year=2026/month=11/day=09/batch.jsonl"),
                command.objectKeys());
    }

    @Test
    void dispatchesEventBridgeScheduledEventAndManualRebuild() {
        RecordingBuildDataMarts useCase = new RecordingBuildDataMarts(new BuildDataMarts.Result(10, 10, 0, 0));
        DatamartsBuilderHandler handler = new DatamartsBuilderHandler(useCase, Duration.ofSeconds(15));

        Map<String, Object> scheduled = Map.of(
                "source", "aws.events",
                "detail-type", "Scheduled Event",
                "detail", Map.of("prefix", "trusted/event_type=VehiclePurchased/"));
        Map<String, Object> scheduledResponse = handler.handleRequest(scheduled, null);
        assertEquals("rebuild", scheduledResponse.get("mode"));
        var cmd1 = assertInstanceOf(BuildDataMarts.Command.RebuildFromPrefix.class, useCase.commands.get(0));
        assertEquals("trusted/event_type=VehiclePurchased/", cmd1.prefix());

        Map<String, Object> manualDefault = Map.of("mode", "rebuild");
        handler.handleRequest(manualDefault, null);
        var cmd2 = assertInstanceOf(BuildDataMarts.Command.RebuildFromPrefix.class, useCase.commands.get(1));
        assertEquals("trusted/", cmd2.prefix());
    }

    private static final class RecordingBuildDataMarts implements BuildDataMarts {
        final List<Command> commands = new ArrayList<>();
        private final Result result;

        RecordingBuildDataMarts(Result result) {
            this.result = result;
        }

        @Override
        public Result execute(Command command) {
            commands.add(command);
            return result;
        }
    }
}
