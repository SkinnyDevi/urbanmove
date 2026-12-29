package com.urbanmove.incidents.infrastructure.out.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.urbanmove.incidents.architecture.ports.out.maintenance.MaintenanceFailure;
import com.urbanmove.incidents.http.BrokenServer;
import com.urbanmove.incidents.http.BrokenServer.Ending;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** `maintenance` caído, mudo o cortado a medias: una sola llamada por operación y conexión cerrada. */
@Timeout(20)
class UnreachableMaintenanceTest {

    private static final MaintenanceFailure UNREACHABLE = new MaintenanceFailure.Unreachable();
    private static final Duration SHORT = Duration.ofMillis(500);

    @ParameterizedTest
    @EnumSource(Ending.class)
    void anIncompleteReplyIsNotRepeated(Ending ending) throws Exception {
        for (String partialReply : new String[] {"", "HTTP/1.1 201 Created\r\nContent-Length: 99\r\n\r\n{\"mai"}) {
            try (BrokenServer server = new BrokenServer(partialReply, ending)) {
                MaintenanceAdapter adapter =
                        MaintenanceAdapter.callingTo(server.url(), SHORT, Clock.systemUTC());
                assertEquals(UNREACHABLE, adapter.open());
                assertEquals(1, server.requests());
                assertEquals(UNREACHABLE, adapter.findActive());
                assertEquals(2, server.requests());
                assertTrue(ending == Ending.CUT || server.clientClosed(2));
            }
        }
    }

    @Test
    void aRefusedConnectionIsUnreachable() throws Exception {
        BrokenServer server = new BrokenServer("", Ending.CUT);
        server.close();
        MaintenanceAdapter adapter = MaintenanceAdapter.callingTo(server.url());
        assertEquals(UNREACHABLE, adapter.open());
        assertEquals(UNREACHABLE, adapter.findActive());
    }
}
