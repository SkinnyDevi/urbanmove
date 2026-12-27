package com.urbanmove.identity.architecture.ports.out.seeding;

import com.urbanmove.identity.architecture.model.access.RoleSet;
import com.urbanmove.identity.architecture.model.account.FullName;
import com.urbanmove.identity.architecture.model.account.UserId;
import com.urbanmove.identity.architecture.model.credential.EmailAddress;

import java.util.List;

/** Puerto de salida que suministra las cuentas iniciales de demostración. */
public interface UserSeedSource {

    List<SeedUser> load();

    /** Definición de una cuenta de demostración a sembrar en el arranque. */
    record SeedUser(UserId userId, EmailAddress email, FullName fullName, RoleSet roles) {
    }
}
