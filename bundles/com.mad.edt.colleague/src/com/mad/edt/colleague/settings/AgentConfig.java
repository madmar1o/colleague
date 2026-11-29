package com.mad.edt.colleague.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.mad.edt.colleague.ColleagueLog;
import com.mad.edt.colleague.ext.Frontmatter;

/**
 * An immutable snapshot of the agent limits read from
 * {@code .colleague/config.yml} of the project. A missing file keeps the
 * values the plugin shipped with; a broken value falls back to its default
 * with a warning rather than breaking the whole turn.
 *
 * <p>{@link #reloadIfChanged()} compares the file stamp - modification time
 * and size - and hands out a fresh snapshot only when it moved. A same-size
 * edit is seen when the editor bumps the modification time, which every
 * normal save does; the watcher polls this check, so an edit takes effect
 * from the next agent turn without a workbench restart.</p>
 */
public final class AgentConfig {

    /**
     * Rounds one agent turn may run when no limit is configured. A value of
     * {@code 0} in the settings file means unlimited; a positive value is the
     * exact budget.
     */
    public static final int DEFAULT_MAX_STEPS = 12;
    /** Tool results longer than this are cut with a truncation notice. */
    public static final int DEFAULT_TOOL_RESULT_CHARS = 4_000;
    /** Same tool call back to back before the loop guard steps in. */
    public static final int DEFAULT_REPEAT_CALL_LIMIT = 2;
    /** Same answer text back to back before the loop guard steps in. */
    public static final int DEFAULT_REPEAT_ANSWER_LIMIT = 2;
    /** Rounds without any state change before the loop guard steps in. */
    public static final int DEFAULT_IDLE_ROUNDS_LIMIT = 4;

    /** File name of the settings file inside {@code .colleague}. */
    public static final String FILE_NAME = "config.yml";

    /** @return key of the turn budget in the settings file */
    public static String keyMaxSteps() {
        return "max-steps";
    }

    /** @return key of the tool result cut in the settings file */
    public static String keyToolResultChars() {
        return "tool-result-chars";
    }

    /** @return key of the repeated tool call threshold in the settings file */
    public static String keyRepeatCallLimit() {
        return "repeat-call-limit";
    }

    /** @return key of the repeated answer text threshold in the settings file */
    public static String keyRepeatAnswerLimit() {
        return "repeat-answer-limit";
    }

    /** @return key of the idle rounds threshold in the settings file */
    public static String keyIdleRoundsLimit() {
        return "idle-rounds-limit";
    }

    /** The file this snapshot came from, may not exist. */
    private final Path ourFile;
    /** Stamp of the file at load time; {@code null} when the file was absent. */
    private final FileStamp ourStamp;

    private final int ourMaxSteps;
    private final int ourToolResultChars;
    private final int ourRepeatCallLimit;
    private final int ourRepeatAnswerLimit;
    private final int ourIdleRoundsLimit;

    private AgentConfig(final Path theFile, final FileStamp theStamp,
        final int theMaxSteps, final int theToolResultChars,
        final int theRepeatCallLimit, final int theRepeatAnswerLimit,
        final int theIdleRoundsLimit) {
        ourFile = theFile;
        ourStamp = theStamp;
        ourMaxSteps = theMaxSteps;
        ourToolResultChars = theToolResultChars;
        ourRepeatCallLimit = theRepeatCallLimit;
        ourRepeatAnswerLimit = theRepeatAnswerLimit;
        ourIdleRoundsLimit = theIdleRoundsLimit;
    }

    /**
     * Returns a file-less snapshot with the shipped defaults. It carries no
     * file stamp, so {@link #reloadIfChanged()} hands back the same object.
     *
     * @return an immutable snapshot of the shipped defaults
     */
    public static AgentConfig defaults() {
        return new AgentConfig(null, null,
            DEFAULT_MAX_STEPS, DEFAULT_TOOL_RESULT_CHARS,
            DEFAULT_REPEAT_CALL_LIMIT, DEFAULT_REPEAT_ANSWER_LIMIT,
            DEFAULT_IDLE_ROUNDS_LIMIT);
    }

    /**
     * Reads the settings file; a missing or unreadable file yields the
     * defaults, an unparsable value falls back to its own default.
     *
     * @param theFile path to {@code .colleague/config.yml}, may be absent
     * @return an immutable snapshot carrying the file stamp for reload checks
     */
    public static AgentConfig load(final Path theFile) {
        final FileStamp stamp = stampOf(theFile);
        Map<String, String> values = Map.of();
        if(stamp != null) {
            try {
                values = Frontmatter.parseFlat(
                    Files.readString(theFile, StandardCharsets.UTF_8));
            } catch(IOException | RuntimeException theFailure) {
                ColleagueLog.warn("Cannot read " + theFile + ": " + theFailure.getMessage());
            }
        }
        return new AgentConfig(theFile, stamp,
            readInt(values, keyMaxSteps(), DEFAULT_MAX_STEPS, 0),
            readInt(values, keyToolResultChars(), DEFAULT_TOOL_RESULT_CHARS, 1),
            readInt(values, keyRepeatCallLimit(), DEFAULT_REPEAT_CALL_LIMIT, 1),
            readInt(values, keyRepeatAnswerLimit(), DEFAULT_REPEAT_ANSWER_LIMIT, 1),
            readInt(values, keyIdleRoundsLimit(), DEFAULT_IDLE_ROUNDS_LIMIT, 1));
    }

    /**
     * Re-reads the file when its stamp moved - the file appeared, changed or
     * disappeared - and otherwise hands back this same snapshot.
     *
     * @return a fresh snapshot after a file change, {@code this} otherwise
     */
    public AgentConfig reloadIfChanged() {
        final FileStamp current = stampOf(ourFile);
        if(java.util.Objects.equals(current, ourStamp)) {
            return this;
        }
        return load(ourFile);
    }

    /**
     * Modification time and size of a file, the cheap change signal.
     *
     * @param theFile file to stat, may be absent
     * @return the stamp, {@code null} when the file does not exist
     */
    private static FileStamp stampOf(final Path theFile) {
        if(theFile == null) {
            return null;
        }
        try {
            if(!Files.isRegularFile(theFile)) {
                return null;
            }
            return new FileStamp(
                Files.getLastModifiedTime(theFile).toMillis(), Files.size(theFile));
        } catch(IOException theFailure) {
            return null;
        }
    }

    /**
     * Reads one integer key out of the parsed file.
     *
     * @param theValues parsed file contents
     * @param theKey key name
     * @param theDefault value to keep when the key is absent or broken
     * @param theMinimum smallest accepted value, smaller ones are rejected
     * @return the file value when valid, the default otherwise
     */
    private static int readInt(final Map<String, String> theValues, final String theKey,
        final int theDefault, final int theMinimum) {
        final String raw = theValues.get(theKey);
        if(raw == null || raw.isEmpty()) {
            return theDefault;
        }
        try {
            final int value = Integer.parseInt(raw);
            if(value < theMinimum) {
                ColleagueLog.warn(keyMessage(theKey, raw, "below " + theMinimum, theDefault));
                return theDefault;
            }
            return value;
        } catch(NumberFormatException theFailure) {
            ColleagueLog.warn(keyMessage(theKey, raw, "not a number", theDefault));
            return theDefault;
        }
    }

    /** @return the warning text naming the broken key and the kept default */
    private static String keyMessage(final String theKey, final String theRaw,
        final String theReason, final int theDefault) {
        return "Setting " + theKey + "='" + theRaw + "' is " + theReason
            + ", keeping " + theDefault;
    }

    /** Modification time and size pair identifying one version of a file. */
    private record FileStamp(long modified, long size) {
    }

    /** @return rounds one turn may run, {@code 0} for unlimited */
    public int maxSteps() {
        return ourMaxSteps;
    }

    /** @return tool result length in characters before truncation */
    public int toolResultChars() {
        return ourToolResultChars;
    }

    /** @return repeated identical tool calls tolerated before the guard acts */
    public int repeatCallLimit() {
        return ourRepeatCallLimit;
    }

    /** @return repeated identical answer texts tolerated before the guard acts */
    public int repeatAnswerLimit() {
        return ourRepeatAnswerLimit;
    }

    /** @return rounds without state change tolerated before the guard acts */
    public int idleRoundsLimit() {
        return ourIdleRoundsLimit;
    }

    /**
     * Tells the page which file the limits came from, so a workspace with
     * several projects can show the one settings file that actually applies.
     *
     * @return path of the settings file, {@code null} for a file-less snapshot
     */
    public Path file() {
        return ourFile;
    }

    /**
     * @return {@code true} when the settings file existed at load time; a
     *         snapshot of shipped defaults without any file answers
     *         {@code false}, as does a path that turned out to be absent
     */
    public boolean loaded() {
        return ourStamp != null;
    }
}
