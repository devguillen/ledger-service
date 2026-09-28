package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.Money;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** {@code expiresInSeconds} defaults to 7 days (604800) when omitted. */
public record AuthorizeHoldRequest(
    @NotNull UUID accountId,
    @NotNull UUID destinationAccountId,
    @NotNull @Positive @Max(Money.MAX_AMOUNT) Long amount,
    @NotBlank String currency,
    @Min(60) @Max(604_800) Long expiresInSeconds) {}
