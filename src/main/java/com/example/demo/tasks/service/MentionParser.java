package com.example.demo.tasks.service;

import com.example.demo.auth.entity.User;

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

    public static Set<User> extractMentionedMembers(String body, Collection<User> projectMembers) {
        Set<User> matched = new LinkedHashSet<>();
        if (body == null || body.isBlank() || projectMembers == null || projectMembers.isEmpty()) {
            return matched;
        }
        String lowerBody = body.toLowerCase(Locale.ROOT);

        // Precompute unambiguous short handles (email local-part & first word of username)
        Map<String, Integer> shortHandleCounts = new HashMap<>();
        for (User member : projectMembers) {
            for (String handle : shortHandlesOf(member)) {
                shortHandleCounts.merge(handle, 1, Integer::sum);
            }
        }

        for (User member : projectMembers) {
            if (member == null || member.getId() == null) {
                continue;
            }
            boolean hit = false;
            if (member.getEmail() != null && !member.getEmail().isBlank()) {
                hit = containsMention(lowerBody, member.getEmail().trim().toLowerCase(Locale.ROOT));
            }
            if (!hit && member.getUsername() != null && !member.getUsername().isBlank()) {
                hit = containsMention(lowerBody, member.getUsername().trim().toLowerCase(Locale.ROOT));
            }
            if (!hit) {
                for (String handle : shortHandlesOf(member)) {
                    if (shortHandleCounts.getOrDefault(handle, 0) == 1 && containsMention(lowerBody, handle)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                matched.add(member);
            }
        }
        return matched;
    }

    private static Set<String> shortHandlesOf(User user) {
        Set<String> handles = new LinkedHashSet<>();
        if (user == null) {
            return handles;
        }
        if (user.getEmail() != null) {
            int at = user.getEmail().indexOf('@');
            if (at > 0) {
                handles.add(user.getEmail().substring(0, at).trim().toLowerCase(Locale.ROOT));
            }
        }
        if (user.getUsername() != null) {
            String trimmed = user.getUsername().trim();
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
