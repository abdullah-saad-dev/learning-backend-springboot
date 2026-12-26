package com.example.demo.project.dtos;

import java.util.UUID;

/**
 * Lightweight projection of a project member containing only the fields needed for
 * {@code @mention} matching and real-time event fan-out (avoiding loading full {@code User}
 * entities and base64 avatar blobs).
 */
public record ProjectMemberSummary(
        UUID id,
        String username,
        String email
) {
}
