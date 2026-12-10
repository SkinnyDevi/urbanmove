package com.urbanmove.datamartsbuilder.architecture.ports.in.build;

import java.util.List;

/** Puerto de entrada para materializar los 7 Data Marts desde S3 trusted/ hacia curated/ y DynamoDB. */
public interface BuildDataMarts {

    Result execute(Command command);

    sealed interface Command permits Command.IncrementalFromKeys, Command.RebuildFromPrefix {

        String correlationId();

        record IncrementalFromKeys(List<String> objectKeys, String correlationId) implements Command {
            public IncrementalFromKeys {
                objectKeys = objectKeys == null ? List.of() : List.copyOf(objectKeys);
            }
        }

        record RebuildFromPrefix(String prefix, String correlationId) implements Command {
        }
    }

    record Result(
            int eventsRead,
            int eventsProcessed,
            int duplicateEventsIgnored,
            int martsWritten) {
    }
}
