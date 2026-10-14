package dev.guillen.ledger.adapters.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.hibernate.validator.constraints.CodePointLength;

public record ReversalRequest(
    @NotBlank
        @CodePointLength(max = FreeText.MAX_LENGTH)
        @Schema(maxLength = FreeText.MAX_LENGTH)
        @Pattern(regexp = FreeText.PATTERN, message = FreeText.MESSAGE)
        String reason) {}
