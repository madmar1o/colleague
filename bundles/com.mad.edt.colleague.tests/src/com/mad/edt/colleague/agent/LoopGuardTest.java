package com.mad.edt.colleague.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.agent.LoopGuard.Verdict;
import com.mad.edt.colleague.llm.ToolCall;

/**
 * The budget of round-trips is a safety rail, not the point of a turn: a
 * turn that makes progress should not be cut off, while a turn that grinds
 * the same groove should stop long before the budget dies. The guard
 * therefore watches three shapes of looping - the same tool call back to
 * back, the same answer text back to back, and rounds that change nothing -
 * and reacts in two stages: the first hit slips a nudge into the
 * conversation telling the model to change approach, the second hit of the
 * same trigger stops the turn with an explanation.
 */
class LoopGuardTest {

    private static final String READ_FILE = "read_file";
    private static final String WRITE_FILE = "write_file";

    private static LoopGuard guard(final int theCallLimit, final int theAnswerLimit,
        final int theIdleLimit) {
        return new LoopGuard(theCallLimit, theAnswerLimit, theIdleLimit);
    }

    private static ToolCall call(final String theName, final String theArgs) {
        return new ToolCall("id-1", theName, theArgs);
    }

    @Test
    @DisplayName("a fresh call and a different call do not trigger anything")
    void differentCallsStayQuiet() {
        final LoopGuard guard = guard(2, 2, 4);

        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(READ_FILE, "{}")));
        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(READ_FILE, "{\"path\":\"a\"}")));
        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(WRITE_FILE, "{\"path\":\"a\"}")));
    }

    @Test
    @DisplayName("the same call back to back nudges, once more stops the turn")
    void repeatedCallNudgesThenStops() {
        final LoopGuard guard = guard(2, 2, 100);

        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(READ_FILE, "{}")));
        final Verdict nudge = guard.recordCall(call(READ_FILE, "{}"));

        Assertions.assertEquals(Verdict.Action.NUDGE, nudge.action());
        Assertions.assertTrue(nudge.text().contains(READ_FILE),
            "the nudge must name what is repeating: " + nudge.text());
        Assertions.assertEquals(Verdict.Action.STOP,
            guard.recordCall(call(READ_FILE, "{}")).action());
    }

    @Test
    @DisplayName("argument spacing does not hide an identical call")
    void argumentSpacingIsNormalized() {
        final LoopGuard guard = guard(2, 2, 100);

        guard.recordCall(call(READ_FILE, "{\"path\": \"a\"}"));
        final Verdict nudge = guard.recordCall(call(READ_FILE, "{ path : \"a\" }"));

        Assertions.assertEquals(Verdict.Action.NUDGE, nudge.action(),
            "the same arguments with different spacing are the same call");
    }

    @Test
    @DisplayName("the same answer text back to back nudges, once more stops")
    void repeatedAnswerNudgesThenStops() {
        final LoopGuard guard = guard(100, 2, 100);

        Assertions.assertEquals(Verdict.NONE, guard.recordAnswer("I will try again"));
        Assertions.assertEquals(Verdict.Action.NUDGE, guard.recordAnswer("I will try again").action());
        Assertions.assertEquals(Verdict.Action.STOP,
            guard.recordAnswer("I will try again").action());
    }

    @Test
    @DisplayName("different answer texts never trigger the guard")
    void differentAnswersStayQuiet() {
        final LoopGuard guard = guard(100, 2, 100);

        Assertions.assertEquals(Verdict.NONE, guard.recordAnswer("first thought"));
        Assertions.assertEquals(Verdict.NONE, guard.recordAnswer("second thought"));
        Assertions.assertEquals(Verdict.NONE, guard.recordAnswer("third thought"));
    }

    @Test
    @DisplayName("rounds that change nothing trigger, a write resets the counter")
    void idleRoundsTriggerAndWriteResets() {
        final LoopGuard guard = guard(100, 100, 3);

        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(READ_FILE, "{\"path\":\"a\"}")));
        Assertions.assertEquals(Verdict.NONE, guard.recordCall(call(READ_FILE, "{\"path\":\"b\"}")));
        final Verdict nudge = guard.recordCall(call(READ_FILE, "{\"path\":\"c\"}"));

        Assertions.assertEquals(Verdict.Action.NUDGE, nudge.action(),
            "three rounds without a state change is the idle threshold");
        Assertions.assertEquals(Verdict.NONE,
            guard.recordCall(call(WRITE_FILE, "{\"path\":\"c\"}")),
            "a state-changing call is progress and resets the idle counter");
    }

    @Test
    @DisplayName("a trigger already nudged stops the turn on its next hit")
    void secondHitOfNudgedTriggerStops() {
        final LoopGuard guard = guard(2, 2, 2);

        guard.recordCall(call(READ_FILE, "{}"));
        Assertions.assertEquals(Verdict.Action.NUDGE, guard.recordCall(call(READ_FILE, "{}")).action());
        Assertions.assertEquals(Verdict.Action.STOP, guard.recordCall(call(READ_FILE, "{}")).action(),
            "the guard already gave its chance, the next hit ends the turn");
    }

    @Test
    @DisplayName("the stop text explains the guard, not the step budget")
    void stopTextNamesTheGuard() {
        final LoopGuard guard = guard(2, 2, 100);

        guard.recordCall(call(READ_FILE, "{}"));
        guard.recordCall(call(READ_FILE, "{}"));
        final Verdict stop = guard.recordCall(call(READ_FILE, "{}"));

        Assertions.assertEquals(Verdict.Action.STOP, stop.action());
        Assertions.assertTrue(stop.text().toLowerCase().contains("loop"),
            "the user must see why the turn ended: " + stop.text());
    }
}
