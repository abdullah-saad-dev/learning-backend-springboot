package com.example.demo.auth.exceptions;

/**
 * Thrown when a domain invariant prevents permanent account deletion
 * (for example, the user is the sole manager of a shared project).
 */
public class AccountDeletionConflictException extends RuntimeException {
    public AccountDeletionConflictException(String message) {
        super(message);
    }
}
