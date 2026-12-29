package com.urbanmove.incidents.infrastructure.http;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** `TimedHttpClient` es la única salida HTTP: otro cliente podría fijar antes la propiedad que evita repeticiones. */
class OnlyHttpClientTest {

    @Test
    void noOtherClassUsesTheHttpClientOfTheJdk() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<String> users = files.filter(Files::isRegularFile)
                    .filter(OnlyHttpClientTest::usesHttpClient)
                    .map(file -> file.getFileName().toString())
                    .toList();
            assertEquals(List.of("TimedHttpClient.java"), users);
        }
    }

    private static boolean usesHttpClient(Path file) {
        try {
            String source = Files.readString(file);
            return source.contains("java.net.http.HttpClient") || source.contains("java.net.http.*")
                    || source.contains("java.net.HttpURLConnection") || source.contains(".openConnection(");
        } catch (IOException unreadable) {
            throw new IllegalStateException("Cannot read " + file, unreadable);
        }
    }
}
