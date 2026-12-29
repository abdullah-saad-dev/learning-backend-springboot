package com.example.demo.auth.exceptions;

/**
 * Thrown by an {@link com.example.demo.auth.otp.port.OtpStore} adapter when its backing
 * store is unreachable or its circuit breaker is open.
 */
public class OtpStorageUnavailableException extends RuntimeException {

    public OtpStorageUnavailableException(String message) {
        super(message);
    }

    public OtpStorageUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
