package com.mad.edt.colleague.chat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonObject;
import com.mad.edt.colleague.settings.AgentConfig;

/**
 * The page and the editor describe the same chat state, so one builder fills
 * both the {@code ready} event on open and the {@code mode}/{@code state}
 * events on change. The payload must be complete on every send: the page
 * re-reads it after a browser reload, when nothing else tells it which profile
 * the chat answers as or which limits the settings file currently holds.
 */
class PageStateEventsTest {

    /** payload fields the page reads */
    private static final String MODE = "mode";
    private static final String ON = "on";
    private static final String PROFILE = "profile";
    private static final String MODEL = "model";
    private static final String LIMITS = "limits";
    private static final String CONFIG_FILE = "config-file";
    private static final String CONFIG_FOUND = "config-found";
    private static final String TRANSPORT = "transport";
    /** fixture values */
    private static final String PLAN = "plan";
    private static final String REVIEWER = "reviewer";
    private static final String QWEN = "qwen3:8b";
    private static final String WEB = "web";
    private static final String EMBEDDED = "embedded";
    private static final String NONE = "";

    @Test
    @DisplayName("the state event carries the mode, the switch, the profile and the model")
    void stateCarriesModeSwitchProfileAndModel() {
        final JsonObject state = PageStateEvents.build(PLAN, false, REVIEWER, QWEN,
            AgentConfig.defaults(), WEB);

        Assertions.assertEquals(PLAN, state.get(MODE).getAsString());
        Assertions.assertFalse(state.get(ON).getAsBoolean());
        Assertions.assertEquals(REVIEWER, state.get(PROFILE).getAsString());
        Assertions.assertEquals(QWEN, state.get(MODEL).getAsString());
    }

    @Test
    @DisplayName("no profile picked means the built-in colleague answers, named as an empty profile")
    void missingProfileAndModelAreEmptyStrings() {
        final JsonObject state = PageStateEvents.build(PLAN, true, null, null,
            AgentConfig.defaults(), WEB);

        Assertions.assertEquals(NONE, state.get(PROFILE).getAsString());
        Assertions.assertEquals(NONE, state.get(MODEL).getAsString());
    }

    @Test
    @DisplayName("the limits section carries every configured threshold under its file key")
    void limitsCarryEveryThresholdUnderItsFileKey() {
        final JsonObject state = PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.defaults(), WEB);

        final JsonObject limits = state.get(LIMITS).getAsJsonObject();
        Assertions.assertEquals(5, limits.size());
        Assertions.assertEquals(AgentConfig.DEFAULT_MAX_STEPS,
            limits.get(AgentConfig.keyMaxSteps()).getAsInt());
        Assertions.assertEquals(AgentConfig.DEFAULT_TOOL_RESULT_CHARS,
            limits.get(AgentConfig.keyToolResultChars()).getAsInt());
        Assertions.assertEquals(AgentConfig.DEFAULT_REPEAT_CALL_LIMIT,
            limits.get(AgentConfig.keyRepeatCallLimit()).getAsInt());
        Assertions.assertEquals(AgentConfig.DEFAULT_REPEAT_ANSWER_LIMIT,
            limits.get(AgentConfig.keyRepeatAnswerLimit()).getAsInt());
        Assertions.assertEquals(AgentConfig.DEFAULT_IDLE_ROUNDS_LIMIT,
            limits.get(AgentConfig.keyIdleRoundsLimit()).getAsInt());
    }

    @Test
    @DisplayName("limits follow the settings file, not the shipped defaults")
    void limitsFollowTheSettingsFile(@TempDir final Path theDir) throws IOException {
        final Path file = theDir.resolve(AgentConfig.FILE_NAME);
        Files.writeString(file, AgentConfig.keyMaxSteps() + ": 3\n"
            + AgentConfig.keyToolResultChars() + ": 500\n", StandardCharsets.UTF_8);

        final JsonObject limits = PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.load(file), WEB).get(LIMITS).getAsJsonObject();

        Assertions.assertEquals(3, limits.get(AgentConfig.keyMaxSteps()).getAsInt());
        Assertions.assertEquals(500, limits.get(AgentConfig.keyToolResultChars()).getAsInt());
        Assertions.assertEquals(AgentConfig.DEFAULT_IDLE_ROUNDS_LIMIT,
            limits.get(AgentConfig.keyIdleRoundsLimit()).getAsInt(),
            "a key the file does not mention keeps its default and is still shown");
    }

    @Test
    @DisplayName("a settings file that exists is named by its path")
    void existingSettingsFileIsNamed(@TempDir final Path theDir) throws IOException {
        final Path file = theDir.resolve(AgentConfig.FILE_NAME);
        Files.writeString(file, AgentConfig.keyMaxSteps() + ": 20\n", StandardCharsets.UTF_8);

        final JsonObject state = PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.load(file), WEB);

        Assertions.assertTrue(state.get(CONFIG_FOUND).getAsBoolean());
        Assertions.assertEquals(file.toString(), state.get(CONFIG_FILE).getAsString());
    }

    @Test
    @DisplayName("a workspace without a settings file says so instead of naming a path")
    void absentSettingsFileIsReportedAsAbsent(@TempDir final Path theDir) {
        final Path file = theDir.resolve(AgentConfig.FILE_NAME);

        final JsonObject state = PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.load(file), WEB);

        Assertions.assertFalse(state.get(CONFIG_FOUND).getAsBoolean());
        Assertions.assertEquals(NONE, state.get(CONFIG_FILE).getAsString());
    }

    @Test
    @DisplayName("a file-less defaults snapshot is absent too")
    void defaultsSnapshotIsReportedAsAbsent() {
        final JsonObject state = PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.defaults(), WEB);

        Assertions.assertFalse(state.get(CONFIG_FOUND).getAsBoolean());
        Assertions.assertEquals(NONE, state.get(CONFIG_FILE).getAsString());
    }

    @Test
    @DisplayName("the page learns whether it is the browser or the embedded tab")
    void transportTravelsInTheState() {
        Assertions.assertEquals(WEB, PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.defaults(), WEB).get(TRANSPORT).getAsString());
        Assertions.assertEquals(EMBEDDED, PageStateEvents.build(PLAN, true, NONE, NONE,
            AgentConfig.defaults(), EMBEDDED).get(TRANSPORT).getAsString());
    }
}
