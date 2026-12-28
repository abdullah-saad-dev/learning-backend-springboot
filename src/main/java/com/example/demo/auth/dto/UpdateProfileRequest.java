package com.example.demo.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Updates display metadata only. Profile avatars are managed exclusively via
 * {@code POST /auth/me/avatar} and {@code DELETE /auth/me/avatar}.
 */
public record UpdateProfileRequest(
        @NotBlank @Size(max = 30, message = "Display name must be at most 30 characters") String username,
        @Size(max = 500, message = "Bio must be at most 500 characters") String bio
) {
}
