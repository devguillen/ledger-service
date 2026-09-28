package dev.guillen.ledger.adapters.in.web.dto;

import jakarta.validation.constraints.NotBlank;

public record OpenAccountRequest(@NotBlank String currency) {}
