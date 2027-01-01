package com.example.demo.cache;

import java.util.List;

/**
 * Bounded, low-cardinality cache namespaces used as both key prefixes and Micrometer
 * {@code cache} tag values to prevent high-cardinality time-series explosions.
 */
public final class CacheNamespaces {

    public static final String USER_PROFILE = "user-profile";
    public static final String PROJECT_ROLE = "project-role";
    public static final String PROJECT_MEMBERS = "project-members";

    public static final List<String> ALL = List.of(
            USER_PROFILE,
            PROJECT_ROLE,
            PROJECT_MEMBERS
    );

    private CacheNamespaces() {
    }
}
