package com.example.demo.tasks.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure parser that turns raw user search text into safe parameters for PostgreSQL hybrid search
 * (exact/prefix task keys, {@code tsvector} full-text search with live prefix matching,
 * escaped {@code LIKE} substring patterns, and {@code pg_trgm} typo-tolerance eligibility).
 */
public final class SearchQueryParser {

    private static final int MAX_QUERY_LENGTH = 200;
    private static final int MAX_TSQUERY_TOKENS = 12;

    private static final Pattern EXACT_KEY_PATTERN =
            Pattern.compile("^([a-z][a-z0-9]{1,9})-(\\d{1,9})$");
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Pattern DIGITS_ONLY_PATTERN =
            Pattern.compile("^\\d+$");

    private SearchQueryParser() {
    }

    public record ParsedSearchQuery(
            String rawTrimmed,
            String lower,
            String likePattern,
            String prefixLikePattern,
            String exactKeyPrefix,
            Integer exactKeyNumber,
            String tsQuery,
            boolean typoEligible
    ) {
    }

    public static ParsedSearchQuery parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_QUERY_LENGTH) {
            trimmed = trimmed.substring(0, MAX_QUERY_LENGTH).trim();
        }
        if (trimmed.isEmpty()) {
            return null;
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        String escaped = escapeLike(lower);
        String likePattern = "%" + escaped + "%";
        String prefixLikePattern = escaped + "%";

        String exactKeyPrefix = null;
        Integer exactKeyNumber = null;
        Matcher keyMatcher = EXACT_KEY_PATTERN.matcher(lower);
        if (keyMatcher.matches()) {
            int parsedNum = Integer.parseInt(keyMatcher.group(2));
            if (parsedNum > 0) {
                exactKeyPrefix = keyMatcher.group(1);
                exactKeyNumber = parsedNum;
            }
        }

        String tsQuery = buildTsQuery(lower);
        boolean typoEligible = lower.length() >= 3
                && exactKeyPrefix == null
                && !DIGITS_ONLY_PATTERN.matcher(lower).matches();

        return new ParsedSearchQuery(
                trimmed,
                lower,
                likePattern,
                prefixLikePattern,
                exactKeyPrefix,
                exactKeyNumber,
                tsQuery,
                typoEligible
        );
    }

    private static String escapeLike(String lower) {
        return lower
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private static String buildTsQuery(String lower) {
        List<String> tokens = new ArrayList<>();
        Matcher tokenMatcher = TOKEN_PATTERN.matcher(lower);
        while (tokenMatcher.find() && tokens.size() < MAX_TSQUERY_TOKENS) {
            tokens.add(tokenMatcher.group());
        }
        if (tokens.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0) {
                sb.append(" & ");
            }
            String token = tokens.get(i);
            sb.append(token);
            if (i == tokens.size() - 1 && token.length() >= 2) {
                sb.append(":*");
            }
        }
        return sb.toString();
    }
}
