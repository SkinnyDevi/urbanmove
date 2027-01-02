package com.urbanmove.identity.architecture.model.account.lifecycle;

import java.util.List;

/** Cuenta recién registrada junto con los eventos de dominio que ha generado. */
public record AccountChange(ActiveAccount account, List<DomainEvent> events) {

    public AccountChange {
        events = List.copyOf(events);
    }
}
