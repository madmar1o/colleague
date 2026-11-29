package com.mad.edt.colleague.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A file watcher that reloads agent limits only when the settings file really
 * changed. The UI polls it on a timer, so a cheap stamp check and a single
 * listener call per edit are the whole contract.
 */
class ConfigWatcherTest {

    @TempDir
    Path dir;

    private Path configFile() {
        return dir.resolve("config.yml");
    }

    private void writeConfig(final String theText) throws IOException {
        Files.writeString(configFile(), theText, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("listener fires once on file edit and current() returns new values")
    void listenerFiresOnceOnEdit() throws IOException {
        writeConfig("max-steps: 12\n");
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<AgentConfig> seen = new AtomicReference<>();
        final ConfigWatcher watcher = new ConfigWatcher(configFile(), theConfig -> {
            calls.incrementAndGet();
            seen.set(theConfig);
        });

        writeConfig("max-steps: 20\n");
        Files.setLastModifiedTime(configFile(),
            FileTime.fromMillis(System.currentTimeMillis() + 5_000));

        Assertions.assertTrue(watcher.tick(), "a changed stamp must report a reload");
        Assertions.assertEquals(1, calls.get(), "one edit - one listener call");
        Assertions.assertEquals(20, seen.get().maxSteps());
        Assertions.assertEquals(20, watcher.current().maxSteps());
    }

    @Test
    @DisplayName("listener stays silent when the file did not change")
    void silentWhenUnchanged() throws IOException {
        writeConfig("max-steps: 12\n");
        final AtomicInteger calls = new AtomicInteger();
        final ConfigWatcher watcher = new ConfigWatcher(configFile(), theConfig -> calls.incrementAndGet());

        Assertions.assertFalse(watcher.tick());
        Assertions.assertFalse(watcher.tick());
        Assertions.assertEquals(0, calls.get(), "no change - no listener noise");
    }

    @Test
    @DisplayName("listener fires when the file appears later")
    void firesWhenFileAppears() throws IOException {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<AgentConfig> seen = new AtomicReference<>();
        final ConfigWatcher watcher = new ConfigWatcher(configFile(), theConfig -> {
            calls.incrementAndGet();
            seen.set(theConfig);
        });

        Files.createDirectories(configFile().getParent());
        writeConfig("max-steps: 30\n");

        Assertions.assertTrue(watcher.tick());
        Assertions.assertEquals(1, calls.get());
        Assertions.assertEquals(30, seen.get().maxSteps());
        Assertions.assertEquals(30, watcher.current().maxSteps());
    }

    @Test
    @DisplayName("listener fires when the file is deleted and receives defaults")
    void firesWhenDeleted() throws IOException {
        writeConfig("max-steps: 20\n");
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<AgentConfig> seen = new AtomicReference<>();
        final ConfigWatcher watcher = new ConfigWatcher(configFile(), theConfig -> {
            calls.incrementAndGet();
            seen.set(theConfig);
        });

        Files.delete(configFile());

        Assertions.assertTrue(watcher.tick());
        Assertions.assertEquals(1, calls.get());
        Assertions.assertEquals(AgentConfig.DEFAULT_MAX_STEPS, seen.get().maxSteps());
        Assertions.assertEquals(AgentConfig.DEFAULT_TOOL_RESULT_CHARS,
            watcher.current().toolResultChars());
    }

    @Test
    @DisplayName("current() returns the loaded snapshot after construction")
    void currentReturnsInitialSnapshot() throws IOException {
        writeConfig("max-steps: 7\n");
        final ConfigWatcher watcher = new ConfigWatcher(configFile(), theConfig -> { });

        Assertions.assertEquals(7, watcher.current().maxSteps());
    }
}
