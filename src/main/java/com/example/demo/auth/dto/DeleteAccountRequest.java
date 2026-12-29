package com.example.demo.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Payload for {@code DELETE /auth/me} requiring the caller's current password
 * before permanently removing their account.
 */
public record DeleteAccountRequest(
        @NotBlank(message = "Password is required")
        String password
) {
}
