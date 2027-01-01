package com.example.demo.auth.events;

import java.util.UUID;

/**
 * Published inside {@code AuthService.updateMe} when a user's profile attributes
 * (such as display name) change, allowing decoupled modules like {@code project}
 * to invalidate derived read caches without creating a reverse dependency from {@code auth}.
 */
public record UserProfileUpdatedEvent(UUID userId) {
}
