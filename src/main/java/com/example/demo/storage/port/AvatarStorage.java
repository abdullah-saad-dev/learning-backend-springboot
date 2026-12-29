package com.example.demo.storage.port;

import com.example.demo.storage.StoredAvatar;

import java.util.Optional;
import java.util.UUID;

/**
 * Technology-agnostic outbound port for storing and deleting user avatar objects.
 * <p>
 * Contract (LSP):
 * <ul>
 *   <li>{@link #store} throws {@link com.example.demo.storage.exceptions.AvatarStorageUnavailableException}
 *       whenever the backing store is unreachable or rejects the write.</li>
 *   <li>{@link #delete} throws {@link com.example.demo.storage.exceptions.AvatarStorageUnavailableException}
 *       whenever the backing store is unreachable or the circuit breaker is open (no-op for null/blank keys).</li>
 *   <li>{@link #deleteQuietly} is strictly best-effort and never throws.</li>
 *   <li>{@link #extractManagedKey} returns a key only for URLs owned by this storage adapter
 *       (empty for {@code null}, blank, legacy {@code data:} URLs, or external hosts).</li>
 * </ul>
 */
public interface AvatarStorage {

    StoredAvatar store(UUID userId, byte[] imageBytes, String contentType);

    void delete(String objectKey);

    void deleteQuietly(String objectKey);

    Optional<String> extractManagedKey(String avatarUrl);
}
