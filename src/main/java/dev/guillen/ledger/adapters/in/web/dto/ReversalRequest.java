package dev.guillen.ledger.adapters.in.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ReversalRequest(
    @NotBlank @Size(max = 500) @Pattern(regexp = FreeText.PATTERN, message = FreeText.MESSAGE)
        String reason) {}
