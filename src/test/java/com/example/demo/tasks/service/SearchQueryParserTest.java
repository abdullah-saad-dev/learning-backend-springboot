package com.example.demo.tasks.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchQueryParserTest {

    @Test
    void returnsNullForNullOrBlankInput() {
        assertNull(SearchQueryParser.parse(null));
        assertNull(SearchQueryParser.parse(""));
        assertNull(SearchQueryParser.parse("   \t\n  "));
    }

    @Test
    void parsesExactTaskKeyAndDisablesTypoTolerance() {
        SearchQueryParser.ParsedSearchQuery upper = SearchQueryParser.parse("TASK-42");
        assertNotNull(upper);
        assertEquals("TASK-42", upper.rawTrimmed());
        assertEquals("task-42", upper.lower());
        assertEquals("task", upper.exactKeyPrefix());
        assertEquals(42, upper.exactKeyNumber());
        assertEquals("task & 42:*", upper.tsQuery());
        assertFalse(upper.typoEligible());

        SearchQueryParser.ParsedSearchQuery lower = SearchQueryParser.parse("prj-1");
        assertNotNull(lower);
        assertEquals("prj", lower.exactKeyPrefix());
        assertEquals(1, lower.exactKeyNumber());
        assertFalse(lower.typoEligible());
    }

    @Test
    void doesNotTreatInvalidKeysOrZeroNumberAsExactKey() {
        SearchQueryParser.ParsedSearchQuery trailingDash = SearchQueryParser.parse("TASK-");
        assertNotNull(trailingDash);
        assertNull(trailingDash.exactKeyPrefix());
        assertNull(trailingDash.exactKeyNumber());

        SearchQueryParser.ParsedSearchQuery singleCharPrefix = SearchQueryParser.parse("a-1");
        assertNotNull(singleCharPrefix);
        assertNull(singleCharPrefix.exactKeyPrefix());
        assertNull(singleCharPrefix.exactKeyNumber());

        SearchQueryParser.ParsedSearchQuery nonKey = SearchQueryParser.parse("foo-bar");
        assertNotNull(nonKey);
        assertNull(nonKey.exactKeyPrefix());
        assertNull(nonKey.exactKeyNumber());
        assertTrue(nonKey.typoEligible());

        SearchQueryParser.ParsedSearchQuery zeroKey = SearchQueryParser.parse("TASK-0");
        assertNotNull(zeroKey);
        assertNull(zeroKey.exactKeyPrefix());
        assertNull(zeroKey.exactKeyNumber());
    }

    @Test
    void escapesLikeWildcardsAndSanitizesTsQueryPunctuation() {
        SearchQueryParser.ParsedSearchQuery parsed =
                SearchQueryParser.parse("foo & (bar):* | !baz 100%_done\\path");
        assertNotNull(parsed);
        assertEquals("%foo & (bar):* | !baz 100\\%\\_done\\\\path%", parsed.likePattern());
        assertEquals("foo & (bar):* | !baz 100\\%\\_done\\\\path%", parsed.prefixLikePattern());
        assertEquals("foo & bar & baz & 100 & done & path:*", parsed.tsQuery());
        assertTrue(parsed.typoEligible());
    }

    @Test
    void returnsNullTsQueryWhenOnlyPunctuationIsPresent() {
        SearchQueryParser.ParsedSearchQuery parsed = SearchQueryParser.parse("& | ! () :*");
        assertNotNull(parsed);
        assertNull(parsed.tsQuery());
    }

    @Test
    void appliesPrefixOperatorOnlyToLastTokenWhenLengthAtLeastTwo() {
        SearchQueryParser.ParsedSearchQuery multi = SearchQueryParser.parse("fix log");
        assertNotNull(multi);
        assertEquals("fix & log:*", multi.tsQuery());

        SearchQueryParser.ParsedSearchQuery shortLast = SearchQueryParser.parse("fix a");
        assertNotNull(shortLast);
        assertEquals("fix & a", shortLast.tsQuery());

        SearchQueryParser.ParsedSearchQuery singleChar = SearchQueryParser.parse("x");
        assertNotNull(singleChar);
        assertEquals("x", singleChar.tsQuery());
        assertFalse(singleChar.typoEligible());
    }

    @Test
    void disablesTypoToleranceForShortOrNumericQueries() {
        assertFalse(SearchQueryParser.parse("ab").typoEligible());
        assertFalse(SearchQueryParser.parse("12345").typoEligible());
        assertTrue(SearchQueryParser.parse("abc").typoEligible());
    }

    @Test
    void capsRawQueryLengthToTwoHundredCharacters() {
        String longQuery = "a".repeat(250);
        SearchQueryParser.ParsedSearchQuery parsed = SearchQueryParser.parse(longQuery);
        assertNotNull(parsed);
        assertEquals(200, parsed.rawTrimmed().length());
        assertEquals(200, parsed.lower().length());
    }
}
