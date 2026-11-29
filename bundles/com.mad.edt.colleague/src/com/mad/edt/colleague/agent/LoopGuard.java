package com.mad.edt.colleague.agent;

import java.util.EnumSet;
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
 * has used its nudge, its next hit returns a stop with an explanation, so a
 * determined loop ends in three or four round-trips instead of burning the
 * whole step budget. A turn that makes progress never meets this guard: the
 * counters reset on any different call or any state-changing tool.</p>
 *
 * <p>One instance belongs to one turn; the loop creates it per run.</p>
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
     * @return the verdict for the round so far
     */
    public Verdict recordCall(final ToolCall theCall) {
        final String name = theCall.getName() == null ? "" : theCall.getName();
        return recordCall(theCall, name.startsWith("write_") || name.startsWith("edit_"));
    }

    /**
     * Records one executed tool call of the turn.
     *
     * @param theCall the call as the model emitted it
     * @param theChangesState whether the tool's executor reports state change
     * @return the verdict for the round so far
     */
    public Verdict recordCall(final ToolCall theCall, final boolean theChangesState) {
        final String signature = theCall.getName() + ' ' + normalize(theCall.getArgumentsJson());
        if(signature.equals(ourLastCallSignature)) {
            ourCallRepeat++;
        } else {
            ourLastCallSignature = signature;
            ourCallRepeat = 1;
        }
        ourIdleRounds = theChangesState ? 0 : ourIdleRounds + 1;
        return evaluate();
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
            "You have answered this turn with exactly the same text twice: " + normalized);
    }

    /**
     * @return the first verdict a call-side trigger is due for, checking the
     *         repeated call before the idle counter
     */
    private Verdict evaluate() {
        Verdict verdict = evaluateTrigger(Trigger.REPEATED_CALL, ourCallRepeat, ourCallLimit,
            "You are repeating the same tool call: " + ourLastCallSignature);
        if(verdict.action() == Verdict.Action.NONE) {
            verdict = evaluateTrigger(Trigger.IDLE_ROUNDS, ourIdleRounds, ourIdleLimit,
                "You have spent " + ourIdleRounds + " round-trips without changing anything"
                    + " in the workspace");
        }
        return verdict;
    }

    /**
     * Turns one counter reaching its threshold into a verdict: the first hit
     * of a trigger spends its nudge, any later hit stops the turn. A limit
     * of two therefore means "the second identical thing in a row is the
     * first warning".
     *
     * @param theTrigger shape being watched
     * @param theCount current consecutive count
     * @param theLimit threshold, values the guard never fires at are skipped
     * @param theReason what to tell the model or the user
     * @return {@code NONE} below the threshold, {@code NUDGE} or {@code STOP} at it
     */
    private Verdict evaluateTrigger(final Trigger theTrigger, final int theCount,
        final int theLimit, final String theReason) {
        if(theLimit < 1 || theCount < theLimit) {
            return Verdict.none();
        }
        if(ourNudged.add(theTrigger)) {
            return Verdict.nudge(theReason + ". Change approach: pick different arguments,"
                + " use a different tool, or finish the turn with an answer.");
        }
        return Verdict.stop("Stopped the turn because it was looping: it repeated"
            + " the same action without progress. The conversation is kept, so the"
            + " task can be continued with a different instruction.");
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
