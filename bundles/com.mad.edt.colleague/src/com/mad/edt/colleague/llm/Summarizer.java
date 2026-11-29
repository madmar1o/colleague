package com.mad.edt.colleague.llm;

import java.util.List;


/**
 * Port for writing the digest of folded-away turns. The conversation owns
 * the decision of what to fold and when; this port owns the words. Keeping
 * it an interface lets the conversation ask a model for a real summary
 * without knowing anything about endpoints, and keeps a deterministic
 * fallback right beside the endpoint it talks to.
 */
public interface Summarizer {

    /**
     * Condenses folded turns into the notes of a single digest.
     *
     * @param theOldBody notes of the digest being replaced, empty when there
     *        was none
     * @param theFolded the turns being folded away, oldest first
     * @param theBudgetChars ceiling the returned notes must respect
     * @return the new digest body, without the marker line
     * @throws Exception when the summary cannot be produced - the caller
     *         falls back to the deterministic cut rather than losing the
     *         folded turns entirely
     */
    String summarize(String theOldBody, List<ChatMessage> theFolded, int theBudgetChars)
        throws Exception;
}
