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
    @DisplayName("idle rounds are counted per round-trip, not per tool call")
    void idleCountsRoundsNotCalls() {
        final LoopGuard guard = guard(100, 100, 3);

        // one round-trip that asks three questions at once: one round, not three
        guard.recordCall(call(READ_FILE, "{\"path\":\"a\"}"));
        guard.recordCall(call(READ_FILE, "{\"path\":\"b\"}"));
        guard.recordCall(call(READ_FILE, "{\"path\":\"c\"}"));
        Assertions.assertEquals(Verdict.NONE, guard.endRound(),
            "several observers in one round-trip are one idle round");
        Assertions.assertEquals(1, guard.idleRounds());

        guard.recordCall(call(READ_FILE, "{\"path\":\"d\"}"));
        guard.endRound();
        guard.recordCall(call(READ_FILE, "{\"path\":\"e\"}"));
        final Verdict nudge = guard.endRound();

        Assertions.assertEquals(Verdict.Action.NUDGE, nudge.action(),
            "the third round-trip without a state change is the idle threshold");
    }

    @Test
    @DisplayName("a state-changing call makes the round it belongs to count as progress")
    void stateChangeResetsTheIdleCounter() {
        final LoopGuard guard = guard(100, 100, 2);

        guard.recordCall(call(READ_FILE, "{\"path\":\"a\"}"));
        Assertions.assertEquals(Verdict.NONE, guard.endRound());
        guard.recordCall(call(WRITE_FILE, "{\"path\":\"a\"}"));
        Assertions.assertEquals(Verdict.NONE, guard.endRound(),
            "the round that wrote is not idle at all");
        Assertions.assertEquals(0, guard.idleRounds());
        Assertions.assertEquals(Verdict.NONE, guard.endRound(),
            "counting restarts after a write, and the hint is not spent twice in a row");
    }

    @Test
    @DisplayName("idleness alone never ends the turn, however many idle rounds")
    void idleAloneNeverStopsTheTurn() {
        final LoopGuard guard = guard(100, 100, 2);

        Assertions.assertEquals(Verdict.Action.NONE, guard.endRound().action(),
            "one idle round is below the threshold");
        Assertions.assertEquals(Verdict.Action.NUDGE, guard.endRound().action(),
            "the second idle round gets the hint");
        for(int round = 0; round < 20; round++) {
            guard.recordCall(call(READ_FILE, "{\"path\":\"" + round + "\"}"));
            final Verdict verdict = guard.endRound();
            Assertions.assertNotEquals(Verdict.Action.STOP, verdict.action(),
                "a turn of observers cannot change the workspace, idleness is not looping");
        }
        Assertions.assertEquals(Verdict.Action.NONE, guard.endRound().action(),
            "the hint is given once per turn, the model is not nagged round after round");
    }

    @Test
    @DisplayName("a platform tool carries its kind in the middle of a prefixed name")
    void prefixedToolNamesStillCountAsProgress() {
        Assertions.assertTrue(LoopGuard.changesWorkspace("mcp_edt_write_module", false));
        Assertions.assertTrue(LoopGuard.changesWorkspace("mcp_edt_run_yaxunit_tests", false));
        Assertions.assertTrue(LoopGuard.changesWorkspace("edit_module", false));
        Assertions.assertFalse(LoopGuard.changesWorkspace("mcp_edt_list_configurations", false));
        Assertions.assertFalse(LoopGuard.changesWorkspace("mcp_edt_get_tool_guide", false));
        Assertions.assertTrue(LoopGuard.changesWorkspace("mcp_edt_read_module", true),
            "the executor's own answer outranks the name");
    }

    @Test
    @DisplayName("the stop text names the call that repeated")
    void stopTextNamesTheRepeatedCall() {
        final LoopGuard guard = guard(2, 2, 100);

        guard.recordCall(call(READ_FILE, "{}"));
        guard.recordCall(call(READ_FILE, "{}"));
        final Verdict stop = guard.recordCall(call(READ_FILE, "{}"));

        Assertions.assertEquals(Verdict.Action.STOP, stop.action());
        Assertions.assertTrue(stop.text().contains(READ_FILE),
            "the user must see which call repeated: " + stop.text());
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
