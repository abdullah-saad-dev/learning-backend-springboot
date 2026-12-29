package com.example.demo.auth.exceptions;

/**
 * Thrown when a sensitive account action (such as account deletion) receives an
 * incorrect current password. Mapped to HTTP {@code 400 Bad Request} so clients do
 * not confuse it with an expired session ({@code 401}).
 */
public class InvalidPasswordException extends RuntimeException {
    public InvalidPasswordException(String message) {
        super(message);
    }
}
