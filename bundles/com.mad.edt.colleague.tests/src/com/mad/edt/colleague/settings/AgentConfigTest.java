package com.mad.edt.colleague.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Agent limits live in {@code .colleague/config.yml} of the project, not in
 * the code: without the file the values are exactly the constants the plugin
 * used before, a broken value falls back to its default with a log entry
 * rather than breaking the whole turn, and a file edit is picked up without
 * restarting the workbench - the watcher only compares the file stamp and
 * hands out a fresh immutable snapshot when it changed.
 */
class AgentConfigTest {

    @TempDir
    Path dir;

    private Path configFile() {
        return dir.resolve("config.yml");
    }

    private void writeConfig(final String theText) throws IOException {
        Files.writeString(configFile(), theText, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("no config file - the defaults are the old constants")
    void defaultsWithoutFile() {
        final AgentConfig config = AgentConfig.load(configFile());

        Assertions.assertEquals(12, config.maxSteps());
        Assertions.assertEquals(4_000, config.toolResultChars());
        Assertions.assertEquals(2, config.repeatCallLimit());
        Assertions.assertEquals(2, config.repeatAnswerLimit());
        Assertions.assertEquals(4, config.idleRoundsLimit());
    }

    @Test
    @DisplayName("a written file overrides the defaults, comments ignored")
    void fileValuesWin(@TempDir final Path theDir) throws IOException {
        final Path file = theDir.resolve("config.yml");
        Files.writeString(file,
            "# budget\nmax-steps: 20\nrepeat-call-limit: 3\n", StandardCharsets.UTF_8);

        final AgentConfig config = AgentConfig.load(file);

        Assertions.assertEquals(20, config.maxSteps());
        Assertions.assertEquals(3, config.repeatCallLimit());
        Assertions.assertEquals(4_000, config.toolResultChars(),
            "a key the file does not mention keeps its default");
    }

    @Test
    @DisplayName("a broken value falls back to its default, the rest still loads")
    void brokenValueFallsBack() throws IOException {
        writeConfig("max-steps: many\ntool-result-chars: 8000\n");

        final AgentConfig config = AgentConfig.load(configFile());

        Assertions.assertEquals(12, config.maxSteps(),
            "a non-numeric value must not poison the whole file");
        Assertions.assertEquals(8_000, config.toolResultChars());
    }

    @Test
    @DisplayName("an edited file is picked up on the next reload check")
    void reloadsAfterEdit() throws IOException {
        writeConfig("max-steps: 12\n");
        final AgentConfig first = AgentConfig.load(configFile());

        writeConfig("max-steps: 20\n");
        Files.setLastModifiedTime(configFile(),
            FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        final AgentConfig second = first.reloadIfChanged();

        Assertions.assertNotSame(first, second, "a changed file must hand out a new snapshot");
        Assertions.assertEquals(20, second.maxSteps());
        Assertions.assertEquals(12, first.maxSteps(), "the old snapshot stays immutable");
    }

    @Test
    @DisplayName("an unchanged file hands back the same snapshot")
    void unchangedFileIsSameSnapshot() throws IOException {
        writeConfig("max-steps: 12\n");
        final AgentConfig first = AgentConfig.load(configFile());

        Assertions.assertSame(first, first.reloadIfChanged());
    }

    @Test
    @DisplayName("a file that appears later is loaded on the next check")
    void appearsLater(@TempDir final Path theDir) throws IOException {
        final Path file = theDir.resolve("nested/config.yml");
        final AgentConfig absent = AgentConfig.load(file);

        Files.createDirectories(file.getParent());
        Files.writeString(file, "max-steps: 30\n", StandardCharsets.UTF_8);
        final AgentConfig loaded = absent.reloadIfChanged();

        Assertions.assertEquals(30, loaded.maxSteps());
    }

    @Test
    @DisplayName("a deleted file falls back to the defaults")
    void deletedFileResets() throws IOException {
        writeConfig("max-steps: 20\n");
        final AgentConfig loaded = AgentConfig.load(configFile());

        Files.delete(configFile());
        final AgentConfig afterDelete = loaded.reloadIfChanged();

        Assertions.assertEquals(12, afterDelete.maxSteps());
    }
}
