package com.example.demo.storage.exceptions;

/**
 * Thrown when an uploaded avatar file fails size, format, or image decoding validation.
 */
public class InvalidAvatarException extends RuntimeException {
    public InvalidAvatarException(String message) {
        super(message);
    }
}
