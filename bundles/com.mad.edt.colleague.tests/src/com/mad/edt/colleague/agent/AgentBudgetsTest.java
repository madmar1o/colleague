package com.mad.edt.colleague.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mad.edt.colleague.settings.AgentConfig;

class AgentBudgetsTest {

    @Test
    void profileOverridesConfig() {
        assertEquals(5, AgentBudgets.forTurn(AgentConfig.defaults(), 5));
    }

    @Test
    void profileZeroFallsToConfig(@TempDir final Path theDir) throws IOException {
        assertEquals(20, AgentBudgets.forTurn(makeConfig(theDir, 20), 0));
    }

    @Test
    void maxStepsZeroMeansUnlimited(@TempDir final Path theDir) throws IOException {
        assertEquals(AgentLoop.UNLIMITED_STEPS, AgentBudgets.forTurn(makeConfig(theDir, 0), 0));
    }

    @Test
    void nullConfigDefaultsToTwelve() {
        assertEquals(12, AgentBudgets.forTurn(null, 0));
    }

    @Test
    void profileFiveWithConfigTwenty(@TempDir final Path theDir) throws IOException {
        assertEquals(5, AgentBudgets.forTurn(makeConfig(theDir, 20), 5));
    }

    /**
     * @param theDir temporary directory handed over by JUnit
     * @param theMaxSteps value to write into the {@code max-steps} key
     * @return the config snapshot read back from the written file
     * @throws IOException when the temporary file cannot be written
     */
    private static AgentConfig makeConfig(final Path theDir, final int theMaxSteps)
        throws IOException {
        final Path file = theDir.resolve("config.yml");
        Files.writeString(file, "max-steps: " + theMaxSteps + "\n");
        return AgentConfig.load(file);
    }
}