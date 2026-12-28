package com.example.demo.storage.exceptions;

/**
 * Thrown when the configured object storage backend is unreachable or its circuit breaker is open.
 */
public class AvatarStorageUnavailableException extends RuntimeException {
    public AvatarStorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
