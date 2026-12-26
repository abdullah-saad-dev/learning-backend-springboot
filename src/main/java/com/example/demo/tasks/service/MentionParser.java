package com.example.demo.tasks.service;

import com.example.demo.auth.entity.User;
import com.example.demo.project.dtos.ProjectMemberSummary;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Extracts {@code @mentions} from a comment body strictly against the members of the
 * task's project so callers cannot notify or probe users outside the tenant boundary.
 */
public final class MentionParser {

    private MentionParser() {
    }

    public static Set<ProjectMemberSummary> extractMentionedSummaries(
            String body,
            Collection<ProjectMemberSummary> projectMembers) {
        Set<ProjectMemberSummary> matched = new LinkedHashSet<>();
        if (body == null || body.isBlank() || projectMembers == null || projectMembers.isEmpty()) {
            return matched;
        }
        String lowerBody = body.toLowerCase(Locale.ROOT);

        // Precompute unambiguous short handles (email local-part & first word of username)
        Map<String, Integer> shortHandleCounts = new HashMap<>();
        for (ProjectMemberSummary member : projectMembers) {
            for (String handle : shortHandlesOf(member != null ? member.username() : null,
                    member != null ? member.email() : null)) {
                shortHandleCounts.merge(handle, 1, Integer::sum);
            }
        }

        for (ProjectMemberSummary member : projectMembers) {
            if (member == null || member.id() == null) {
                continue;
            }
            if (matchesMember(lowerBody, member.username(), member.email(), shortHandleCounts)) {
                matched.add(member);
            }
        }
        return matched;
    }

    public static Set<User> extractMentionedMembers(String body, Collection<User> projectMembers) {
        Set<User> matched = new LinkedHashSet<>();
        if (body == null || body.isBlank() || projectMembers == null || projectMembers.isEmpty()) {
            return matched;
        }
        String lowerBody = body.toLowerCase(Locale.ROOT);

        Map<String, Integer> shortHandleCounts = new HashMap<>();
        for (User member : projectMembers) {
            for (String handle : shortHandlesOf(member != null ? member.getUsername() : null,
                    member != null ? member.getEmail() : null)) {
                shortHandleCounts.merge(handle, 1, Integer::sum);
            }
        }

        for (User member : projectMembers) {
            if (member == null || member.getId() == null) {
                continue;
            }
            if (matchesMember(lowerBody, member.getUsername(), member.getEmail(), shortHandleCounts)) {
                matched.add(member);
            }
        }
        return matched;
    }

    private static boolean matchesMember(String lowerBody,
                                         String username,
                                         String email,
                                         Map<String, Integer> shortHandleCounts) {
        boolean hit = false;
        if (email != null && !email.isBlank()) {
            hit = containsMention(lowerBody, email.trim().toLowerCase(Locale.ROOT));
        }
        if (!hit && username != null && !username.isBlank()) {
            hit = containsMention(lowerBody, username.trim().toLowerCase(Locale.ROOT));
        }
        if (!hit) {
            for (String handle : shortHandlesOf(username, email)) {
                if (shortHandleCounts.getOrDefault(handle, 0) == 1 && containsMention(lowerBody, handle)) {
                    hit = true;
                    break;
                }
            }
        }
        return hit;
    }

    private static Set<String> shortHandlesOf(String username, String email) {
        Set<String> handles = new LinkedHashSet<>();
        if (email != null) {
            int at = email.indexOf('@');
            if (at > 0) {
                handles.add(email.substring(0, at).trim().toLowerCase(Locale.ROOT));
            }
        }
        if (username != null) {
            String trimmed = username.trim();
            if (!trimmed.isEmpty()) {
                String firstWord = trimmed.split("\\s+")[0].toLowerCase(Locale.ROOT);
                if (!firstWord.isEmpty()) {
                    handles.add(firstWord);
                }
            }
        }
        return handles;
    }

    private static boolean containsMention(String lowerBody, String needle) {
        if (needle.isEmpty()) {
            return false;
        }
        String token = "@" + needle;
        int from = 0;
        while ((from = lowerBody.indexOf(token, from)) >= 0) {
            boolean validStart = from == 0 || !isWordChar(lowerBody.charAt(from - 1));
            int end = from + token.length();
            boolean validEnd = end == lowerBody.length() || isBoundaryAfter(lowerBody.charAt(end));
            if (validStart && validEnd) {
                return true;
            }
            from += 1;
        }
        return false;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }

    private static boolean isBoundaryAfter(char c) {
        return Character.isWhitespace(c) || ".,!?;:)]}'\"".indexOf(c) >= 0;
    }
}
