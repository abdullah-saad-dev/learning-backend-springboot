package com.example.demo.project;

/**
 * Tri-state cached membership/role value stored under {@code project-role:<projectId>:<userId>}.
 * Storing {@link #NONE} explicitly avoids repeated database queries for non-members while
 * still returning 404 Not Found to preserve cross-tenant isolation.
 */
public enum CachedProjectRole {
    MANAGER,
    MEMBER,
    NONE
}
