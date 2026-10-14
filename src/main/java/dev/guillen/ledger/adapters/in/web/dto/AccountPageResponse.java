package dev.guillen.ledger.adapters.in.web.dto;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** A page of the caller's accounts, oldest first; {@code nextCursor} is null on the last page. */
public record AccountPageResponse(List<AccountResponse> items, @Nullable String nextCursor) {}
