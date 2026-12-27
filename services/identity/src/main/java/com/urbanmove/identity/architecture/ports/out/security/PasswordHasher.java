package com.urbanmove.identity.architecture.ports.out.security;

import com.urbanmove.identity.architecture.model.credential.NewPassword;
import com.urbanmove.identity.architecture.model.credential.PasswordHash;
import com.urbanmove.identity.architecture.model.credential.RawPassword;

/** Puerto de salida para calcular y verificar hashes criptográficos de contraseñas. */
public interface PasswordHasher {

    PasswordHash hash(NewPassword password);

    boolean verify(RawPassword password, PasswordHash hash);

    void verifyDummy(RawPassword password);
}
