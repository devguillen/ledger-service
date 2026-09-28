package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.Money;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record CaptureHoldRequest(@NotNull @Positive @Max(Money.MAX_AMOUNT) Long amount) {}
