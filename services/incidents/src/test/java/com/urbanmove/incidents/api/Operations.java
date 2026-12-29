package com.urbanmove.incidents.api;

import static com.urbanmove.incidents.api.ApiScenario.VALID_REPORT;

import java.util.List;

/** Una petición válida, sin token, por cada operación de `/incidents`. */
public interface Operations {

    Call REPORT = Call.post("/incidents", VALID_REPORT);
    Call LIST = Call.get("/incidents");
    Call GET = Call.get("/incidents/inc-0089");
    Call START = Call.post("/incidents/inc-0089/start", "");
    Call RESOLVE = Call.post("/incidents/inc-0089/resolve", "{\"resolution\": \"Fixed.\"}");
    Call REJECT = Call.post("/incidents/inc-0089/reject", "{\"reason\": \"Duplicate.\"}");
    Call RETRY_RELAY = Call.post("/incidents/inc-0089/retry-relay", "");

    List<Call> ALL = List.of(REPORT, LIST, GET, START, RESOLVE, REJECT, RETRY_RELAY);

    /** Las mismas operaciones con todos sus datos mal. */
    List<Call> INVALID = List.of(
            broken(Call.post("/incidents", "not json")),
            Call.get("/incidents?limit=0&status=UNKNOWN"),
            Call.get("/incidents/NOT-AN-ID"),
            broken(Call.post("/incidents/NOT-AN-ID/start", "")),
            broken(Call.post("/incidents/NOT-AN-ID/resolve", "not json")),
            broken(Call.post("/incidents/NOT-AN-ID/reject", "not json")),
            broken(Call.post("/incidents/NOT-AN-ID/retry-relay", "")));

    private static Call broken(Call call) {
        return call.without("Idempotency-Key");
    }
}
