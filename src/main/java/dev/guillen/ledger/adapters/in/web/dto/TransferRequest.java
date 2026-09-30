package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.Money;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** {@code amount} is in integer minor units of {@code currency}. */
public record TransferRequest(
    @NotNull UUID sourceAccountId,
    @NotNull UUID destinationAccountId,
    @NotNull @Positive @Max(Money.MAX_AMOUNT) Long amount,
    @NotBlank String currency,
    @Size(max = 500) @Pattern(regexp = FreeText.PATTERN, message = FreeText.MESSAGE)
        String description) {}
