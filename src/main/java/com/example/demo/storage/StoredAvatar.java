package com.example.demo.storage;

/**
 * Value returned after storing a sanitized avatar image in object storage.
 */
public record StoredAvatar(
        String objectKey,
        String publicUrl
) {
}
