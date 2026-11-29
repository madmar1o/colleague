package com.mad.edt.colleague.agent;

import com.mad.edt.colleague.settings.AgentConfig;

/**
 * Pure helper that decides how many rounds one agent turn may run, combining
 * the per-profile budget with the global agent config.
 */
public final class AgentBudgets {

    private AgentBudgets() {
    }

    /**
     * Returns the round budget for a single turn.
     *
     * @param theConfig agent config snapshot, may be {@code null}
     * @param theProfileMaxSteps per-profile budget from frontmatter, {@code 0} means "not set"
     * @return the budget, possibly {@link AgentLoop#UNLIMITED_STEPS}
     */
    public static int forTurn(final AgentConfig theConfig, final int theProfileMaxSteps) {
        if(theProfileMaxSteps > 0) {
            return theProfileMaxSteps;
        }
        if(theConfig == null) {
            return AgentConfig.DEFAULT_MAX_STEPS;
        }
        if(theConfig.maxSteps() == 0) {
            return AgentLoop.UNLIMITED_STEPS;
        }
        return theConfig.maxSteps();
    }
}