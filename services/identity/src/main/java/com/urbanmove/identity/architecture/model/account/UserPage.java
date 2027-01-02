package com.urbanmove.identity.architecture.model.account;

import com.urbanmove.identity.architecture.model.account.lifecycle.UserAccount;
import java.util.List;
import java.util.Optional;

/** Página de cuentas, de la más antigua a la más reciente, con cursor si hay más. */
public record UserPage(List<UserAccount> items, Optional<String> nextCursor) {

    public UserPage {
        items = List.copyOf(items);
    }
}
