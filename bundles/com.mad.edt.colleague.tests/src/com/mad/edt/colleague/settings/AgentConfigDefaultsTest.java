package com.mad.edt.colleague.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A defaults snapshot exists without any file on disk so a caller can build
 * a loop with the shipped limits before the project settings are known.
 */
class AgentConfigDefaultsTest {

    @Test
    @DisplayName("defaults() returns the shipped limit values")
    void defaultsReturnShippedValues() {
        final AgentConfig config = AgentConfig.defaults();

        Assertions.assertEquals(12, config.maxSteps());
        Assertions.assertEquals(4_000, config.toolResultChars());
        Assertions.assertEquals(2, config.repeatCallLimit());
        Assertions.assertEquals(2, config.repeatAnswerLimit());
        Assertions.assertEquals(4, config.idleRoundsLimit());
    }

    @Test
    @DisplayName("defaults() snapshot is stable across reload checks")
    void defaultsReloadReturnsSameObject() {
        final AgentConfig config = AgentConfig.defaults();

        Assertions.assertSame(config, config.reloadIfChanged(),
            "a file-less defaults snapshot has nothing to watch");
    }
}
