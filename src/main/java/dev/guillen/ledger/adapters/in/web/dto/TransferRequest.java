package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.hibernate.validator.constraints.CodePointLength;

/** {@code amount} is in integer minor units of {@code currency}. */
public record TransferRequest(
    @NotNull UUID sourceAccountId,
    @NotNull UUID destinationAccountId,
    @NotNull @Positive @Max(Money.MAX_AMOUNT) Long amount,
    @NotBlank String currency,
    @CodePointLength(max = FreeText.MAX_LENGTH)
        @Schema(maxLength = FreeText.MAX_LENGTH)
        @Pattern(regexp = FreeText.PATTERN, message = FreeText.MESSAGE)
        String description) {}
