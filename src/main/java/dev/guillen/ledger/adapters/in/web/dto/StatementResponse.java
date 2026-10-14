package dev.guillen.ledger.adapters.in.web.dto;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** A page of entries, newest first; {@code nextCursor} is null on the last page. */
public record StatementResponse(List<StatementEntryResponse> items, @Nullable String nextCursor) {}
