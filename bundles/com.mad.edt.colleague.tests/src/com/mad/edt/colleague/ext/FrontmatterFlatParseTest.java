package com.mad.edt.colleague.ext;

import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The same parser that reads markdown frontmatter also reads a flat
 * {@code key: value} settings file: no fences, whole-line {@code #} comments,
 * blank lines allowed anywhere. One parser for both shapes keeps the settings
 * file and the profile headers behaving identically - only the first colon
 * separates key from value, BOM and CRLF are invisible, and a line without a
 * colon is skipped rather than fatal.
 */
class FrontmatterFlatParseTest {

    @Test
    @DisplayName("flat key: value lines become the settings map")
    void parsesPlainPairs() {
        final Map<String, String> parsed = Frontmatter.parseFlat(
            "max-steps: 12\ntool-result-chars: 4000\n");

        Assertions.assertEquals("12", parsed.get("max-steps"));
        Assertions.assertEquals("4000", parsed.get("tool-result-chars"));
    }

    @Test
    @DisplayName("comment and blank lines are skipped, a value keeps its colons")
    void skipsCommentsAndKeepsColonsInValue() {
        final Map<String, String> parsed = Frontmatter.parseFlat(
            "# budget of one turn\n\nmax-steps: 12\n"
                + "note: run: carefully\n   # indented comment\n");

        Assertions.assertEquals(2, parsed.size(),
            "comments and blank lines must not become entries");
        Assertions.assertEquals("12", parsed.get("max-steps"));
        Assertions.assertEquals("run: carefully", parsed.get("note"),
            "only the first colon separates key from value");
    }

    @Test
    @DisplayName("BOM, CRLF and a line without a colon are tolerated")
    void toleratesBomCrlfAndGarbageLines() {
        final Map<String, String> parsed = Frontmatter.parseFlat(
            "\uFEFFmax-steps: 20\r\nnonsense line\r\nidle-rounds: 4\r\n");

        Assertions.assertEquals("20", parsed.get("max-steps"),
            "the BOM must not hide the first key");
        Assertions.assertEquals("4", parsed.get("idle-rounds"));
        Assertions.assertEquals(2, parsed.size(),
            "a line without a colon is skipped, not fatal");
    }

    @Test
    @DisplayName("null and empty text give an empty map, not an exception")
    void emptyTextIsEmpty() {
        Assertions.assertTrue(Frontmatter.parseFlat(null).isEmpty());
        Assertions.assertTrue(Frontmatter.parseFlat("   \n\n").isEmpty());
    }
}
