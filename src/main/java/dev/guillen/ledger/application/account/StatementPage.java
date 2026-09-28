package dev.guillen.ledger.application.account;

import java.util.List;

/** One page of a statement; {@code nextBeforeSeq} is null on the last page. */
public record StatementPage(List<StatementEntry> items, Long nextBeforeSeq) {}
