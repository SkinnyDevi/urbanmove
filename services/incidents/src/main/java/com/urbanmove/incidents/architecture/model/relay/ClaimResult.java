package com.urbanmove.incidents.architecture.model.relay;

import com.urbanmove.incidents.architecture.model.relay.lifecycle.Failed;
import com.urbanmove.incidents.architecture.model.relay.lifecycle.Sending;

/** Resultado de reclamar un relé pendiente. */
public sealed interface ClaimResult {

    /** Intento reservado para quien lo reclama. */
    record Claimed(Sending sending) implements ClaimResult {}

    /** El último intento caducó sin resultado, así que no se envía otra vez. */
    record Exhausted(Failed failed) implements ClaimResult {}

    /** Aún no ha vencido. */
    record NotDue() implements ClaimResult {}
}
