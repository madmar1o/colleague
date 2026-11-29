package com.mad.edt.colleague.agent;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonParser;
import com.mad.edt.colleague.llm.ToolCall;
import com.mad.edt.colleague.settings.AgentConfig;

/**
 * Detects a turn that grinds the same groove instead of making progress.
 * Three shapes count as looping: the same tool call back to back, the same
 * answer text back to back, and rounds that change nothing in the workspace.
 *
 * <p>The reaction is in two stages. The first hit of a trigger returns a
 * nudge - a short instruction the loop appends to the conversation so the
 * model sees what it is repeating and can change approach. Once a trigger
 * has used its nudge, its next hit returns a stop naming what repeated, so a
 * determined loop ends in three or four round-trips instead of burning the
 * whole step budget. A turn that makes progress never meets this guard: the
 * counters reset on any different call or any state-changing tool.</p>
 *
 * <p>Idle rounds are the exception to the second stage. A round that changes
 * nothing is normal for a turn whose job is to look around - listing tools,
 * reading a guide - and several observers in one round-trip are one round,
 * not several. So the idle trigger only ever hints once and never stops the
 * turn; what stops a turn is the same call or the same answer coming back
 * again, which no investigation justifies.</p>
 *
 * <p>One instance belongs to one turn; the loop creates it per run and calls
 * {@link #endRound()} once per round-trip, after the round's calls.</p>
 */
public final class LoopGuard {

    /** Which shape of looping a verdict refers to. */
    public enum Trigger {
        /** the same tool call back to back */
        REPEATED_CALL,
        /** the same answer text back to back */
        REPEATED_ANSWER,
        /** rounds that changed nothing in the workspace */
        IDLE_ROUNDS
    }

    /**
     * What the guard decided after the last recorded event.
     *
     * @param action what the loop should do
     * @param text nudge or stop text, empty for {@link Action#NONE}
     */
    public record Verdict(Action action, String text) {

        /** A round that triggered nothing. */
        public static final Verdict NONE = new Verdict(Action.NONE, "");

        /** What the loop does with a verdict. */
        public enum Action {
            /** keep going */
            NONE,
            /** append the text to the conversation and keep going */
            NUDGE,
            /** end the turn and show the text to the user */
            STOP
        }

        static Verdict none() {
            return new Verdict(Action.NONE, "");
        }

        static Verdict nudge(final String theText) {
            return new Verdict(Action.NUDGE, theText);
        }

        static Verdict stop(final String theText) {
            return new Verdict(Action.STOP, theText);
        }
    }

    /**
     * Triggers that only ever hint. Idleness is one of them: a turn of
     * observers cannot change the workspace at all, so changing nothing says
     * nothing about looping and the guard has no business ending such a turn.
     */
    private static final Set<Trigger> HINT_ONLY_TRIGGERS = EnumSet.of(Trigger.IDLE_ROUNDS);

    /**
     * Name fragments of a tool that touches the workspace. Used only when the
     * executor stays silent about it, which is the common case for tools the
     * platform contributes under a prefixed name such as {@code mcp_edt_...}.
     */
    private static final String[] WRITE_MARKERS = {
        "write", "edit", "delete", "remove", "create", "update", "apply", "rename", "run",
    };

    /** Same call back to back tolerated before the guard acts. */
    private final int ourCallLimit;
    /** Same answer text back to back tolerated before the guard acts. */
    private final int ourAnswerLimit;
    /** Rounds without a state change tolerated before the guard acts. */
    private final int ourIdleLimit;

    /** Triggers that already spent their nudge in this turn. */
    private final Set<Trigger> ourNudged = EnumSet.noneOf(Trigger.class);

    private String ourLastCallSignature;
    private int ourCallRepeat;
    private String ourLastAnswer;
    private int ourAnswerRepeat;
    private int ourIdleRounds;
    /** Whether any call of the round being executed changed the workspace. */
    private boolean ourRoundChangedState;

    /**
     * @param theCallLimit same call back to back tolerated, values below two never fire
     * @param theAnswerLimit same answer text back to back tolerated, below two never fires
     * @param theIdleLimit rounds without a state change tolerated, below one never fires
     */
    public LoopGuard(final int theCallLimit, final int theAnswerLimit, final int theIdleLimit) {
        ourCallLimit = theCallLimit;
        ourAnswerLimit = theAnswerLimit;
        ourIdleLimit = theIdleLimit;
    }

    /**
     * @return a guard built from the shipped config defaults, for a loop that
     *         was handed no configured guard of its own
     */
    public static LoopGuard fromDefaults() {
        return new LoopGuard(AgentConfig.DEFAULT_REPEAT_CALL_LIMIT,
            AgentConfig.DEFAULT_REPEAT_ANSWER_LIMIT, AgentConfig.DEFAULT_IDLE_ROUNDS_LIMIT);
    }

    /**
     * Builds a guard from a config snapshot.
     *
     * @param theConfig config snapshot, {@code null} falls back to the shipped
     *            defaults
     * @return a guard with thresholds taken from the config
     */
    public static LoopGuard fromConfig(final AgentConfig theConfig) {
        if(theConfig == null) {
            return fromDefaults();
        }
        return new LoopGuard(theConfig.repeatCallLimit(),
            theConfig.repeatAnswerLimit(), theConfig.idleRoundsLimit());
    }

    /**
     * Records one executed tool call, deciding the state-change flag from
     * the tool name: write and edit tools change the workspace, everything
     * else is treated as observation. A caller that knows the executor's
     * real {@link IToolExecutor#changesState()} uses the two-argument form.
     *
     * @param theCall the call as the model emitted it
     * @return the verdict for the call itself; the idle counter is decided at
     *         the end of the round, see {@link #endRound()}
     */
    public Verdict recordCall(final ToolCall theCall) {
        final String name = theCall.getName() == null ? "" : theCall.getName();
        return recordCall(theCall, changesWorkspace(name, false));
    }

    /**
     * Records one executed tool call of the turn.
     *
     * @param theCall the call as the model emitted it
     * @param theChangesState whether the tool's executor reports state change
     * @return the verdict for the call itself; the idle counter is decided at
     *         the end of the round, see {@link #endRound()}
     */
    public Verdict recordCall(final ToolCall theCall, final boolean theChangesState) {
        final String signature = theCall.getName() + ' ' + normalize(theCall.getArgumentsJson());
        if(signature.equals(ourLastCallSignature)) {
            ourCallRepeat++;
        } else {
            ourLastCallSignature = signature;
            ourCallRepeat = 1;
        }
        if(theChangesState) {
            ourRoundChangedState = true;
        }
        return evaluateTrigger(Trigger.REPEATED_CALL, ourCallRepeat, ourCallLimit,
            "You are repeating the same tool call: " + ourLastCallSignature,
            "the same tool call: " + ourLastCallSignature);
    }

    /**
     * Closes one round-trip of the turn: several tool calls decided in the
     * same round-trip are one round for the guard, because a model that asks
     * three questions at once is working, not looping.
     *
     * @return the idle verdict of the round, {@code NONE} when the round
     *         changed the workspace or the hint was already given
     */
    public Verdict endRound() {
        ourIdleRounds = ourRoundChangedState ? 0 : ourIdleRounds + 1;
        ourRoundChangedState = false;
        return evaluateTrigger(Trigger.IDLE_ROUNDS, ourIdleRounds, ourIdleLimit,
            "You have spent " + ourIdleRounds + " round-trips without changing anything"
                + " in the workspace", null);
    }

    /**
     * @return idle round-trips counted so far in this turn, for the tests that
     *         check the counter restarts after a state change
     */
    int idleRounds() {
        return ourIdleRounds;
    }

    /**
     * Decides whether a tool call counts as progress for the idle counter.
     * The executor's own answer wins; when it stays silent the name decides,
     * since a tool contributed by the platform carries its kind in the middle
     * of a prefixed name such as {@code mcp_edt_write_module}.
     *
     * @param theToolName name of the tool as the model sees it
     * @param theExecutorSaysSo what {@link IToolExecutor#changesState()} reported
     * @return {@code true} when the call may change the workspace
     */
    public static boolean changesWorkspace(final String theToolName,
        final boolean theExecutorSaysSo) {
        if(theExecutorSaysSo) {
            return true;
        }
        if(theToolName == null) {
            return false;
        }
        final String lowerCaseName = theToolName.toLowerCase(Locale.ROOT);
        for(final String marker : WRITE_MARKERS) {
            if(lowerCaseName.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Records the answer text of a round the model ended without a tool call.
     * Blank text - the signature of a cut-off reasoning pass - is not an
     * answer and is not counted.
     *
     * @param theText answer text of the round
     * @return the verdict for the round
     */
    public Verdict recordAnswer(final String theText) {
        if(theText == null || theText.isBlank()) {
            return Verdict.none();
        }
        final String normalized = theText.trim();
        if(normalized.equals(ourLastAnswer)) {
            ourAnswerRepeat++;
        } else {
            ourLastAnswer = normalized;
            ourAnswerRepeat = 1;
        }
        return evaluateTrigger(Trigger.REPEATED_ANSWER, ourAnswerRepeat, ourAnswerLimit,
            "You have answered this turn with exactly the same text twice: " + normalized,
            "the same answer text");
    }

    /**
     * Turns one counter reaching its threshold into a verdict: the first hit
     * of a trigger spends its nudge, any later hit stops the turn. A limit
     * of two therefore means "the second identical thing in a row is the
     * first warning". A hint-only trigger (idleness) stops at its nudge: it
     * has already told the model what it noticed, and repeating the hint or
     * acting on it is not the model's fault.
     *
     * @param theTrigger shape being watched
     * @param theCount current consecutive count
     * @param theLimit threshold, values the guard never fires at are skipped
     * @param theReason what to tell the model when nudging
     * @param theSubject what was repeated, named in the stop text the user sees
     * @return {@code NONE} below the threshold, {@code NUDGE} or {@code STOP} at it
     */
    private Verdict evaluateTrigger(final Trigger theTrigger, final int theCount,
        final int theLimit, final String theReason, final String theSubject) {
        if(theLimit < 1 || theCount < theLimit) {
            return Verdict.none();
        }
        if(ourNudged.add(theTrigger)) {
            return Verdict.nudge(theReason + ". Change approach: pick different arguments,"
                + " use a different tool, or finish the turn with an answer.");
        }
        if(HINT_ONLY_TRIGGERS.contains(theTrigger)) {
            return Verdict.none();
        }
        return Verdict.stop("Stopped the turn because it was looping: it repeated " + theSubject
            + " without progress. The conversation is kept, so the task can be continued"
            + " with a different instruction.");
    }

    /**
     * Canonicalizes a JSON arguments object so the same call written with
     * different spacing or key order counts as one repeat.
     *
     * @param theJson arguments as emitted by the model, may be malformed
     * @return canonical JSON, or the text with whitespace collapsed when it
     *         does not parse
     */
    private static String normalize(final String theJson) {
        if(theJson == null || theJson.isBlank()) {
            return "";
        }
        try {
            return JsonParser.parseString(theJson).toString();
        } catch(RuntimeException theFailure) {
            // JsonSyntaxException is a RuntimeException; any parse failure or
            // non-object payload falls back to a whitespace-collapsed text
            return theJson.trim().replaceAll("\\s+", " ");
        }
    }
}
