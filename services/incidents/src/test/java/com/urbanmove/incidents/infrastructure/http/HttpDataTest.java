package com.urbanmove.incidents.infrastructure.http;

import static com.urbanmove.incidents.unit.IncidentSamples.CORRELATION_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.model.vehicle.ZoneId;
import com.urbanmove.incidents.infrastructure.http.CurrentRequest.RequestContext;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Datos con los que se forman las peticiones y se leen las respuestas. */
class HttpDataTest {

    @ParameterizedTest
    @ValueSource(strings = {"http://host:80", "http://host:80/", "http://host:80//"})
    void theBaseUrlAdmitsAFinalSlash(String base) {
        assertEquals(URI.create("http://host:80/path?a=b,c"), new ServiceUrl(URI.create(base)).at("/path?a=b,c"));
    }

    @Test
    void theRequestContextIsCompleteAndHidesTheCredential() {
        RequestContext context = new RequestContext("Bearer private", CORRELATION_ID);
        assertFalse(context.toString().contains("private"));
        assertTrue(context.toString().contains(CORRELATION_ID.toString()));
        assertThrows(NullPointerException.class, () -> new RequestContext(null, CORRELATION_ID));
        assertThrows(NullPointerException.class, () -> new RequestContext("Bearer private", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "null", "[]", "\"text\"", "{", "{} {}", "{} garbage", "<html></html>"})
    void onlyACompleteObjectIsRead(String text) {
        assertEquals(Optional.empty(), JsonObject.parse(text));
    }

    @Test
    void aFieldMustBeAValidText() {
        assertEquals(Optional.of(new ZoneId("tafira")), zoneIn("{\"zoneId\": \"tafira\", \"unknown\": 1}"));
        for (String invalid : List.of("{}", "{\"zoneId\": null}", "{\"zoneId\": 7}", "{\"zoneId\": \"NOT VALID\"}")) {
            assertEquals(Optional.empty(), zoneIn(invalid));
        }
    }

    @Test
    void aListMustContainOnlyObjects() {
        assertEquals(Optional.of(0), sizeOfItemsIn("{\"items\": []}"));
        assertEquals(Optional.of(2), sizeOfItemsIn("{\"items\": [{}, {}]}"));
        for (String invalid : List.of("{}", "{\"items\": null}", "{\"items\": {}}", "{\"items\": [{}, 1]}")) {
            assertEquals(Optional.empty(), sizeOfItemsIn(invalid));
        }
    }

    private static Optional<ZoneId> zoneIn(String text) {
        return JsonObject.parse(text).orElseThrow().value("zoneId", ZoneId::parse);
    }

    private static Optional<Integer> sizeOfItemsIn(String text) {
        return JsonObject.parse(text).orElseThrow().objects("items").map(List::size);
    }
}
