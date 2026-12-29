package com.example.demo.auth.events;

import java.util.UUID;

/**
 * Published after an account-deletion transaction commits so external resources
 * (Redis JWT revocation, object-storage avatars, and live SSE streams) are cleaned up
 * without holding database connections or deleting files on rolled-back transactions.
 */
public record UserAccountDeletedEvent(UUID userId, String email, String avatarUrl) {
}
