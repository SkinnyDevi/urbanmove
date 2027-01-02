package com.urbanmove.identity.architecture.ports.out.security;

import com.urbanmove.identity.architecture.model.account.lifecycle.ActiveAccount;
import com.urbanmove.identity.architecture.ports.in.authentication.AccessToken;
import java.time.Instant;

/** Puerto de salida para emitir tokens JWT de acceso para cuentas activas. */
public interface TokenIssuer {

    AccessToken issue(ActiveAccount account, Instant issuedAt);
}
