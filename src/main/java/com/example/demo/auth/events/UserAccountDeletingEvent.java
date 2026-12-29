package com.example.demo.auth.events;

import java.util.UUID;

/**
 * Published synchronously inside the account-deletion transaction before the user row
 * is removed. Listeners may veto deletion by throwing
 * {@link com.example.demo.auth.exceptions.AccountDeletionConflictException} or perform
 * transactional cleanup such as removing solo projects.
 */
public record UserAccountDeletingEvent(UUID userId, String email) {
}
