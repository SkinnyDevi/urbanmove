package com.urbanmove.history.application.port;

import java.util.List;

import com.urbanmove.history.domain.HistoryEvent;

/** Página de resultados históricos con cursor opaco. */
public record HistoryPage(List<HistoryEvent> items, String nextCursor) {
}
