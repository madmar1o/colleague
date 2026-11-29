package com.mad.edt.colleague.ext;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parses a --- delimited key:value header out of a markdown file and
 * returns the header fields plus the untouched body. Shared by skills,
 * commands and agent profiles so each format stays a thin reader over one
 * parser. Only the first colon of a header line separates key from value,
 * so a value may carry colons of its own, and the raw text may arrive with
 * a byte-order mark or CRLF endings from any editor.
 */
public final class Frontmatter {

    private static final char BYTE_ORDER_MARK = '\uFEFF';
    private static final String FENCE = "---";
    private static final char COMMENT = '#';

    private final Map<String, String> fields;
    private final String body;

    private Frontmatter(final Map<String, String> theFields, final String theBody) {
        fields = Collections.unmodifiableMap(theFields);
        body = theBody;
    }

    /**
     * Splits the raw file text into header fields and body. A file without a
     * leading fence keeps its whole text as the body and no fields.
     *
     * @param theRaw full file text, CRLF and BOM tolerated
     * @return parsed header fields and the body after the closing fence
     */
    public static Frontmatter split(final String theRaw) {
        String text = theRaw == null ? "" : theRaw;
        if(!text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK) {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n");
        final HeaderSplit split = splitHeader(text);
        return new Frontmatter(split.fields(), split.rest().strip());
    }

    /**
     * Reads a flat settings file: {@code key: value} lines with no fences,
     * whole-line {@code #} comments and blank lines anywhere. The same rules
     * as the frontmatter header apply - only the first colon separates key
     * from value, a line without a colon is skipped, BOM and CRLF tolerated -
     * so a settings file and a profile header parse identically.
     *
     * @param theRaw full file text, {@code null} treated as empty
     * @return unmodifiable map of keys to trimmed values, in file order
     */
    public static Map<String, String> parseFlat(final String theRaw) {
        String text = theRaw == null ? "" : theRaw;
        if(!text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK) {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n");
        final Map<String, String> parsed = new LinkedHashMap<>();
        for(final String line : text.split("\n")) {
            final String trimmed = line.trim();
            if(trimmed.isEmpty() || trimmed.charAt(0) == COMMENT) {
                continue;
            }
            final int colon = trimmed.indexOf(':');
            if(colon <= 0) {
                continue;
            }
            parsed.put(trimmed.substring(0, colon).trim(),
                trimmed.substring(colon + 1).trim());
        }
        return Collections.unmodifiableMap(parsed);
    }

    /**
     * Cuts the fenced header off the normalized text and parses its fields.
     *
     * @param theText text without BOM, LF-only line endings
     * @return the header fields and the text after the closing fence
     */
    private static HeaderSplit splitHeader(final String theText) {
        final Map<String, String> parsed = new LinkedHashMap<>();
        String rest = theText;
        if(!theText.startsWith(FENCE + "\n")) {
            return new HeaderSplit(parsed, rest);
        }
        final int closing = theText.indexOf("\n" + FENCE, FENCE.length() + 1);
        if(closing <= 0) {
            return new HeaderSplit(parsed, rest);
        }
        final String header = theText.substring(FENCE.length() + 1, closing);
        final int bodyStart = theText.indexOf('\n', closing + FENCE.length() + 1);
        rest = bodyStart < 0 ? "" : theText.substring(bodyStart + 1);
        for(final String line : header.split("\n")) {
            final int colon = line.indexOf(':');
            if(colon <= 0) {
                continue;
            }
            parsed.put(line.substring(0, colon).trim(),
                line.substring(colon + 1).trim());
        }
        return new HeaderSplit(parsed, rest);
    }

    /** Header fields of a fenced block and the text that follows it. */
    private record HeaderSplit(Map<String, String> fields, String rest) {
    }

    /** @return unmodifiable map of header keys to trimmed values */
    public Map<String, String> fields() {
        return fields;
    }

    /** @return the body below the header, stripped */
    public String body() {
        return body;
    }
}
