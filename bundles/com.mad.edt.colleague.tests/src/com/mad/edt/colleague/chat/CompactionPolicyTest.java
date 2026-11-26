package com.mad.edt.colleague.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.llm.ChatMessage;
import com.mad.edt.colleague.llm.PromptTokens;
import com.mad.edt.colleague.llm.ToolCall;

/**
 * Pins the token-budget compaction rules: the verbatim tail is chosen by a
 * share of the model window rather than by a fixed message count, folding
 * stops at whole exchanges, and a folded agent turn leaves a "tool:" line in
 * the digest so the fact that the agent did something survives the fold.
 */
class CompactionPolicyTest {

    private static final int WINDOW = 32_768;

    /** Tail budget in tokens for the window above. */
    private static final int TAIL_TOKENS = WINDOW * CompactionPolicy.TAIL_BUDGET_PERCENT / 100;

    private static String text(final int theChars, final char theLetter) {
        final StringBuilder builder = new StringBuilder(theChars);
        for(int index = 0; index < theChars; index++) {
            builder.append(theLetter);
        }
        return builder.toString();
    }

    /** Builds exchanges of equal size: question and answer of the given length. */
    private static List<ChatMessage> exchanges(final int theCount, final int theChars) {
        final List<ChatMessage> history = new ArrayList<>();
        for(int index = 0; index < theCount; index++) {
            history.add(ChatMessage.user("q" + index + ' ' + text(theChars, 'a')));
            history.add(ChatMessage.assistant("a" + index + ' ' + text(theChars, 'b')));
        }
        return history;
    }

    /** Token count the same way the budget scan counts it: one estimate. */
    private static int tokensOf(final List<ChatMessage> theMessages, final int theFrom) {
        int characters = 0;
        for(int index = theFrom; index < theMessages.size(); index++) {
            characters += theMessages.get(index).getContent().length();
        }
        return PromptTokens.estimateForCharacters(characters);
    }

    @Test
    void tailIsChosenByTokenBudgetNotByMessageCount() {
        // BDD1: window 32768, 20 exchanges of 400 chars each - the whole
        // dialog fits the 50% tail budget, so nothing is folded away
        final List<ChatMessage> history = exchanges(20, 400);
        final int foldUntil = CompactionPolicy.foldUntilIndex(history, WINDOW, Integer.valueOf(0), Integer.valueOf(0));

        assertTrue(tokensOf(history, 0) <= TAIL_TOKENS,
            "the fixture must fit the tail budget, was " + tokensOf(history, 0));
        assertEquals(0, foldUntil, "a dialog inside the tail budget folds nothing");
    }

    @Test
    void tailStaysMaximalWithinBudgetAndFoldsWholeExchanges() {
        // 40 exchanges of 1000 chars: the tail budget cannot hold all of them
        final List<ChatMessage> history = exchanges(40, 1000);
        final int foldUntil = CompactionPolicy.foldUntilIndex(history, WINDOW, Integer.valueOf(0), Integer.valueOf(0));

        assertTrue(foldUntil > 0, "an oversized dialog must fold something");
        assertEquals(0, foldUntil % 2, "folding must not split an exchange: " + foldUntil);
        // the tail is maximal: one exchange more would cross the budget
        assertTrue(tokensOf(history, foldUntil) <= TAIL_TOKENS,
            "tail exceeds the budget: " + tokensOf(history, foldUntil));
        assertTrue(tokensOf(history, foldUntil - 2) > TAIL_TOKENS,
            "the tail could have been longer - folding is not minimal");
        // the newest exchange always survives verbatim
        assertTrue(foldUntil <= history.size() - 2);
        assertEquals("a39 " + text(1000, 'b'), history.get(history.size() - 1).getContent());
    }

    @Test
    void pendingTurnIsCountedAgainstTheBudgetBeforeTheTailIsChosen() {
        // a huge question about to be sent leaves little room for the tail
        final List<ChatMessage> history = exchanges(10, 1000);
        final int foldUntil = CompactionPolicy.foldUntilIndex(history, WINDOW, Integer.valueOf(20_000), Integer.valueOf(0));

        assertTrue(foldUntil > 0, "a huge pending turn must shrink the tail");
        assertTrue(tokensOf(history, foldUntil) < tokensOf(history, 0),
            "the pending turn was not accounted for: the tail did not shrink");
    }

    @Test
    void foldedAgentTurnLeavesAToolLineInTheDigest() {
        // BDD5: an assistant turn that called read_file twice, then the tool
        // results, then the final answer
        final List<ChatMessage> history = new ArrayList<>();
        history.add(ChatMessage.user("find the bug"));
        history.add(ChatMessage.assistantToolCalls("", List.of(
            new ToolCall("id1", "read_file", "{}"),
            new ToolCall("id2", "read_file", "{}"))));
        history.add(ChatMessage.toolResult("id1", "first file body"));
        history.add(ChatMessage.toolResult("id2", "second file body"));
        history.add(ChatMessage.assistant("the bug is in line 7"));

        final String digest = CompactionPolicy.fallbackDigestBody("", history, 1_800);

        assertTrue(digest.contains("tool: read_file(2 calls)"),
            "the digest lost the agent activity: " + digest);
        assertTrue(digest.contains("Q: find the bug"), digest);
        assertTrue(digest.contains("A: the bug is in line 7"), digest);
        // tool result bodies themselves are noise: they are not replayed
        assertTrue(!digest.contains("first file body"), digest);
    }

    @Test
    void digestBudgetScalesWithTheWindow() {
        final int small = WINDOW * CompactionPolicy.DIGEST_BUDGET_PERCENT / 100;
        final String body = CompactionPolicy.fallbackDigestBody(
            "", exchanges(40, 1000), small);

        assertTrue(body.length() <= small, "digest body " + body.length() + " > " + small);
        assertTrue(body.length() > 0);
    }
}
